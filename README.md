# Invoice Extraction Service

[![CI](https://github.com/asahal7/Async-Job-Queue-Engine/actions/workflows/ci.yml/badge.svg)](https://github.com/asahal7/Async-Job-Queue-Engine/actions/workflows/ci.yml)

Send the raw text of an invoice and get structured, checked data back. A worker asks an LLM (Gemini) to read the invoice, and Java verifies the answer before anyone relies on it.

The project is mainly about reliability: a submitted job is not lost when RabbitMQ, PostgreSQL or a worker goes down, and a wrong answer from the model is flagged instead of passed on.

**Stack:** Java 21, Spring Boot 3.3, PostgreSQL 16, RabbitMQ 3.13, Flyway, Gemini API, Testcontainers, Docker Compose, GitHub Actions

## How it works

```mermaid
flowchart LR
    Client -->|POST /jobs| API[api-service]
    API -->|job + outbox row,<br/>one transaction| DB[(PostgreSQL)]
    API -->|outbox publisher,<br/>waits for confirm| Q[[jobs.extract]]
    Q --> W[worker-service]
    W -->|claim, save result| DB
    W -->|invoice text| LLM[Gemini]
    W -->|temporary error| R[[retry queues<br/>5 s, 30 s, 2 min]]
    R -->|delay over| Q
    Q -->|cannot be processed| D[[jobs.dead]]
```

| Status | Meaning |
|---|---|
| `PENDING` | Waiting for a worker, or for the next retry |
| `PROCESSING` | A worker has claimed the job |
| `COMPLETED` | Extracted, and every check passed |
| `NEEDS_REVIEW` | Extracted, but at least one check failed; `reviewReasons` says which |
| `FAILED` | Permanent error, or retries used up; can be retried by hand |

## Results

All numbers were measured on an 8 GB Apple Silicon Mac with Docker limited to 4 GB.

**Load test with a fake extractor** (three runs). 1,000 jobs submitted at once, every message sent twice, 100 consumers in one worker process, 10% permanent failures and 10% needing one retry:

| | |
|---|---|
| Lost jobs, or jobs in the wrong final state | 0 |
| Duplicate extractor calls | 0 (1,100 needed, 1,100 made, from 2,000 messages plus retries) |
| Throughput | 93 to 97 jobs/s with a simulated 800 ms per call |

**Extraction quality with real Gemini** (`gemini-3.5-flash-lite`, one run, [details](evaluation/results.md)). 50 invented invoices in five layouts, three languages and four currencies:

| | |
|---|---|
| Fields correct | 1,136 of 1,136 |
| Good invoices accepted | 40 of 40 |
| Invoices with a deliberate defect sent to review | 10 of 10 |

These invoices are clean, computer-generated text, so this shows that the pipeline works. It does not predict accuracy on real invoices, which are messier.

**Failures covered by tests:** worker killed with SIGKILL mid-job, worker cut off from the broker, RabbitMQ stopped during submits, PostgreSQL restarted mid-job, rate limits, timeouts, malformed messages, and unusable model output. There are 127 automated tests, and CI runs all of them.

## Run it

You need Docker and a [Gemini API key](https://aistudio.google.com/apikey).

```sh
cp .env.example .env        # set the two passwords and GEMINI_API_KEY
docker compose up --build
```

No key? Set `EXTRACTOR_PROVIDER=stub` in `.env`. The stub always returns the same invented invoice.

```sh
curl -i localhost:8080/jobs \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-1' \
  -d '{"type": "INVOICE_EXTRACTION", "text": "PENBRIGHT JOINERY LTD\nInvoice No: PJ-0417  Date: 3 April 2025\nOak shelf 4 x 62.50 = 250.00\nSubtotal GBP 250.00, VAT 50.00, Total 300.00"}'

curl localhost:8080/jobs/<jobId>
```

A finished job looks like this (timestamps left out):

```json
{
  "jobId": "3614f95a-1351-4fef-a725-a9ecae905ed1",
  "type": "INVOICE_EXTRACTION",
  "status": "COMPLETED",
  "attempts": 1,
  "lastError": null,
  "result": {
    "supplier": "PENBRIGHT JOINERY LTD",
    "invoiceNumber": "PJ-0417",
    "date": "2025-04-03",
    "currency": "GBP",
    "lineItems": [{"description": "Oak shelf", "quantity": "4", "unitPrice": "62.50", "amount": "250.00"}],
    "subtotal": "250.00",
    "tax": "50.00",
    "total": "300.00"
  },
  "reviewReasons": null
}
```

Amounts are strings so that clients do not read money into floating point numbers.

## API

| Request | Success | Errors |
|---|---|---|
| `POST /jobs` | 202 | 400 invalid input, 413 body over 256 KB, 422 `Idempotency-Key` reused with another body |
| `GET /jobs/{id}` | 200 | 400 malformed id, 404 unknown job |
| `POST /jobs/{id}/retry` | 202 | 404 unknown job, 409 job is not `FAILED` |

`text` can be up to 20,000 characters. Sending the same `Idempotency-Key` and body again returns the original job with `Idempotent-Replayed: true`. Errors are `application/problem+json`. There is a [Postman collection](postman/invoice-extraction.postman_collection.json) for all of this.

## Design

- **No lost jobs.** The job and an outbox row are saved in one transaction. A publisher sends the message and marks it sent only after RabbitMQ confirms it.
- **One owner per job.** A worker claims a job with a single conditional `UPDATE`, so a duplicate message finds the job taken and is dropped.
- **Crash recovery.** RabbitMQ redelivers the message of a lost worker, and the next worker takes the job over. Every claim gets a new fencing token, so a worker that was only cut off cannot overwrite the newer result later.
- **Bounded retries.** Temporary errors are retried after 5 s, 30 s and 2 min. Permanent errors are not retried. The queue also has a delivery limit, so no message can loop forever.
- **Untrusted model output.** Every field is checked by type, format and range. Line items must add up to the subtotal, and subtotal plus tax must equal the total, all in `BigDecimal`. Supplier and invoice number must appear in the submitted text.

## Tests

You need JDK 21 and Docker. No API key is used.

```sh
(cd api-service && mvn package)
(cd worker-service && mvn package)    # includes the load test
(cd system-tests && mvn test)         # runs the two jars built above in containers
```

To repeat the evaluation with real Gemini, which takes about five minutes: `evaluation/run.sh`.

## Limits

- There is no authentication, so do not expose the API publicly as it is.
- A job in `NEEDS_REVIEW` shows its reasons, but there is no way to correct or approve it yet.
- Work can run twice if a worker is cut off but still alive. Only one result is saved, but Gemini is called twice.
- Request pacing is per worker process. With several workers, divide `GEMINI_REQUESTS_PER_MINUTE` between them.
- PostgreSQL and RabbitMQ run as single instances without persistent volumes in the Compose setup.

## Project structure

```
api-service/       REST API, database migrations, outbox publisher
worker-service/    queue consumer, Gemini client, validation, retries
system-tests/      tests that run both services as real processes
evaluation/        invented invoices, answer key, results
postman/           API collection
```

## Connect

- LinkedIn: [abdimaalik-sahal](https://linkedin.com/in/abdimaalik-sahal-33bbab336/)
- GitHub: [asahal7](https://github.com/asahal7)
