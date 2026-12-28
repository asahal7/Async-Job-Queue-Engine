package com.abdimaalik.worker;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import com.abdimaalik.worker.extraction.InvoiceExtractor;

/**
 * Scriptable stand-in for the LLM. Tests give each invoice text a list of steps, one per call; the last
 * step repeats. Tests use a unique text per job, so calls are counted per job.
 */
public class FakeExtractor implements InvoiceExtractor {

    @FunctionalInterface
    public interface Step {
        String run() throws InterruptedException;
    }

    private final Map<String, Queue<Step>> scripts = new ConcurrentHashMap<>();
    private final Map<String, List<Long>> calls = new ConcurrentHashMap<>();

    public void script(String text, Step... steps) {
        scripts.put(text, new ArrayDeque<>(List.of(steps)));
    }

    @Override
    public String extract(String text) throws InterruptedException {
        calls.computeIfAbsent(text, t -> new CopyOnWriteArrayList<>()).add(System.nanoTime());
        Queue<Step> script = scripts.get(text);
        if (script == null) {
            throw new IllegalStateException("No script for this text");
        }
        Step step;
        synchronized (script) {
            step = script.size() > 1 ? script.poll() : script.peek();
        }
        return step.run();
    }

    public int callCount(String text) {
        return calls.getOrDefault(text, List.of()).size();
    }

    /** When each call for this text started, from System.nanoTime(). */
    public List<Long> callTimes(String text) {
        return calls.getOrDefault(text, List.of());
    }

    @TestConfiguration
    public static class Config {
        @Bean
        @Primary
        FakeExtractor fakeExtractor() {
            return new FakeExtractor();
        }
    }
}
