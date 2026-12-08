# Async Job Queue Engine

A distributed job processing system built in Java and Spring Boot, designed around the guarantees required for reliable async execution — idempotent processing, formal job state management, and at-least-once delivery semantics.

---

## Architecture

Two-service architecture communicating via RabbitMQ:

```
┌─────────────────┐        ┌─────────────┐        ┌──────────────────┐
│   API Service   │───────▶│  RabbitMQ   │───────▶│  Worker Service  │
│  (Job Submit)   │        │   (Queue)   │        │  (Job Processor) │
└─────────────────┘        └─────────────┘        └──────────────────┘
         │                                                  │
         └──────────────┬───────────────────────────────────┘
                        ▼
                  ┌──────────────┐
                  │  PostgreSQL  │
                  │ (Job State)  │
                  └──────────────┘
```

**API Service** — accepts job submission requests, persists initial job state, and publishes messages to RabbitMQ.

**Worker Service** — listens for messages on the queue, processes jobs, and updates job state in PostgreSQL.

---

## Job State Machine

Every job transitions through a formal state machine:

```
PENDING ──▶ PROCESSING ──▶ COMPLETED
                │
                └──────────▶ FAILED
```

State is persisted in PostgreSQL, ensuring durability across service restarts.

---

## Key Engineering Decisions

**Idempotent job processing** — each job carries a unique ID. Before doing any work, the worker claims the job with a single conditional `UPDATE … SET status = 'PROCESSING' WHERE id = ? AND status = 'PENDING'` (compare-and-set in PostgreSQL). Exactly one delivery can win the claim, even across concurrent consumers and worker replicas. Any other delivery of the same job is acknowledged and skipped without doing the work, whether the job is already `COMPLETED`/`FAILED` or another worker is running it right now.

**At-least-once delivery** — RabbitMQ redelivers a message if the worker holding it disconnects before acknowledging it. If that redelivered message finds its job still in `PROCESSING`, the worker that held it is gone, so the redelivery takes the job over instead of skipping it. A crashed worker therefore never leaves a job stuck. Together with the claim, every job reaches a terminal state, and its work runs once unless the worker running it loses its broker connection mid-job.

**Decoupled services** — the API service never calls the worker directly. All communication flows through the queue, allowing each service to scale and fail independently.

**Durable job state** — PostgreSQL acts as the source of truth for job state, not the queue. This means job status is queryable and survives broker restarts.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language | Java |
| Framework | Spring Boot |
| Messaging | RabbitMQ |
| Database | PostgreSQL |
| ORM | Spring Data JPA |
| Orchestration | Docker Compose |

---

## Running Locally

**Prerequisites:** Docker and Docker Compose installed.

```
git clone https://github.com/asahal7/Async-Job-Queue-Engine.git
cd Async-Job-Queue-Engine
docker-compose -f infrastructure/docker/docker-compose.yml up --build
```

All services and infrastructure spin up via Docker Compose. No manual database or broker setup required.

---

## API Endpoints

| Method | Endpoint | Description |
|---|---|---|
| POST | `/jobs` | Submit a new job |
| GET | `/jobs/{id}` | Get job status by ID |

**POST `/jobs` request body:**
```json
{
  "type": "your-job-type",
  "payload": "your-job-payload"
}
```

---

## Results

**1,000 concurrent jobs, each delivered twice → 2,000 deliveries, 1,000 executions: 0 duplicate executions, 0 lost, 0 stuck.**

[`JobQueueConcurrencyTest`](worker-service/src/test/java/com/abdimaalik/worker/JobQueueConcurrencyTest.java) runs the real worker against real PostgreSQL and RabbitMQ (JUnit 5 + Testcontainers):

- 32 producer threads submit 1,000 jobs at the same moment, the same way the API service does it (persist `PENDING`, then publish). Every 10th job is set up to fail.
- Every message is then published a second time to simulate duplicate delivery. The two copies sit next to each other in the queue, so they reach two of the 100 competing consumers (prefetch = 1) at almost the same moment. In a logged run, all 1,000 duplicates arrived while the first copy was still `PROCESSING`, a real race on the claim.
- The test then checks that every job reached its expected terminal state (`COMPLETED`, or `FAILED` with its error message), that none was lost or left in `PENDING`/`PROCESSING`, that every job's work ran exactly once, and that the queue is empty.
- A second test covers crash recovery: a job left in `PROCESSING` is skipped by an ordinary duplicate, taken over by a redelivered message, and never re-run once it is terminal.
- Disabling the claim makes the main test fail with duplicate executions, so the test really detects the problem.

| Metric | Result |
|---|---|
| Jobs submitted | 1,000 (32 concurrent producers) |
| Messages delivered | 2,000 (1,000 injected duplicates) |
| Job executions | 1,000 (0 duplicate executions, 1,000 duplicates skipped) |
| COMPLETED / FAILED | 900 / 100 (exactly as expected) |
| Lost / stuck / wrong state | 0 / 0 / 0 |
| Messages left in queue | 0 |
| Submission throughput | 630–1,650 jobs/s (DB write + 2 publishes per job) |
| End-to-end throughput | 31.0–32.6 jobs/s: 93–98% of the 33.3 jobs/s maximum for 100 workers × 3 s of simulated work |
| Submit-to-terminal time | 30.7–32.3 s |

Measured on an 8 GB Apple Silicon Mac (Docker limited to 4 GB); ranges cover two runs. The correctness results were identical in both runs. End-to-end throughput is capped by the worker's fixed 3 s `simulateWork` delay. The figure shows how close the queue gets to that cap, not how fast the hardware is.

Run it (Docker required; skipped automatically if Docker is unavailable):

```
cd worker-service
mvn test -Dtest=JobQueueConcurrencyTest
```

---

## Project Structure

```
├── api-service/                    # Job submission and REST API
├── worker-service/                 # Job processing and queue listeners
└── infrastructure/
    └── docker/
        └── docker-compose.yml      # Full local orchestration
```

---

## Connect

- LinkedIn: [abdimaalik-sahal](https://linkedin.com/in/abdimaalik-sahal-33bbab336/)
- GitHub: [asahal7](https://github.com/asahal7)
