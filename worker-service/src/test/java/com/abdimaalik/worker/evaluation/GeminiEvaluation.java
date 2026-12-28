package com.abdimaalik.worker.evaluation;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.abdimaalik.worker.extraction.GeminiInvoiceExtractor;
import com.abdimaalik.worker.extraction.GeminiProperties;
import com.abdimaalik.worker.extraction.InvoiceExtractor;
import com.abdimaalik.worker.extraction.TransientExtractionException;
import com.abdimaalik.worker.validation.Invoice;
import com.abdimaalik.worker.validation.Invoice.LineItem;
import com.abdimaalik.worker.validation.InvoiceValidator;
import com.abdimaalik.worker.validation.ValidationResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Runs the 50 invented invoices through real Gemini and the production validator, then compares every field
 * with the known answer. Costs API quota, so it only runs when asked for (see evaluation/run.sh).
 */
class GeminiEvaluation {

    private static final Path DIR = Path.of("..", "evaluation");
    private static final int MAX_TRIES = 6;

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, int[]> scores = new LinkedHashMap<>(); // field -> {correct, checked}
    private final List<String> mistakes = new ArrayList<>();
    private int retries;

    @Test
    @EnabledIfSystemProperty(named = "eval", matches = "true")
    void evaluate() throws Exception {
        String model = System.getenv().getOrDefault("GEMINI_MODEL", "gemini-3.5-flash-lite");
        int perMinute = Integer.parseInt(System.getenv().getOrDefault("GEMINI_REQUESTS_PER_MINUTE", "10"));
        InvoiceExtractor extractor = new GeminiInvoiceExtractor(new GeminiProperties(System.getenv("GEMINI_API_KEY"), model,
                "https://generativelanguage.googleapis.com", Duration.ofSeconds(30), perMinute), json);
        InvoiceValidator validator = new InvoiceValidator(Clock.systemUTC());

        int answered = 0;
        int goodAccepted = 0;
        int goodTotal = 0;
        int defectsCaught = 0;
        int defectsTotal = 0;
        int acceptedWithMistakes = 0;
        JsonNode invoices = json.readTree(DIR.resolve("invoices.json").toFile());
        for (JsonNode invoice : invoices) {
            String id = invoice.path("id").asText();
            boolean defective = !invoice.path("defect").isNull();
            String text = invoice.path("text").asText();
            String output = extractWithRetries(extractor, text);
            if (output == null) {
                mistakes.add(id + ": no answer from Gemini");
                continue;
            }
            answered++;
            ValidationResult result = validator.validate(output, text);
            int mistakesBefore = mistakes.size();
            compare(id, invoice.path("expected"), result.invoice());
            boolean correct = mistakes.size() == mistakesBefore;

            if (defective) {
                defectsTotal++;
                defectsCaught += result.accepted() ? 0 : 1;
            } else {
                goodTotal++;
                goodAccepted += result.accepted() ? 1 : 0;
                if (!result.accepted()) {
                    mistakes.add(id + ": good invoice sent to review: " + result.problems());
                }
            }
            if (result.accepted() && (!correct || defective)) {
                acceptedWithMistakes++;
            }
            System.out.println(id + (result.accepted() ? " COMPLETED" : " NEEDS_REVIEW") + (correct ? "" : " (fields wrong)"));
        }

        StringBuilder report = new StringBuilder("# Evaluation results\n\n")
                .append("Model `").append(model).append("`, ").append(LocalDate.now()).append(", one run, ")
                .append(answered).append(" of ").append(invoices.size()).append(" invoices answered, ")
                .append(retries).append(" retried calls. All invoices are invented.\n\n")
                .append("| Field | Correct | Checked | Accuracy |\n|---|---|---|---|\n");
        int[] all = new int[2];
        scores.forEach((field, s) -> {
            all[0] += s[0];
            all[1] += s[1];
            report.append(row(field, s));
        });
        report.append(row("**All fields**", all)).append("\n| Decision | Result |\n|---|---|\n")
                .append("| Good invoices accepted (COMPLETED) | ").append(goodAccepted).append(" of ").append(goodTotal).append(" |\n")
                .append("| Defective invoices caught (NEEDS_REVIEW) | ").append(defectsCaught).append(" of ").append(defectsTotal).append(" |\n")
                .append("| Accepted although something was wrong | ").append(acceptedWithMistakes).append(" |\n\n## Mistakes\n\n");
        if (mistakes.isEmpty()) {
            report.append("None.\n");
        }
        mistakes.forEach(m -> report.append("- ").append(m).append('\n'));
        Files.writeString(DIR.resolve("results.md"), report);
        System.out.println(report);
    }

    private String extractWithRetries(InvoiceExtractor extractor, String text) throws InterruptedException {
        for (int attempt = 1; attempt <= MAX_TRIES; attempt++) {
            try {
                return extractor.extract(text);
            } catch (TransientExtractionException e) {
                retries++;
                System.out.println("  temporary error, waiting: " + e.getMessage());
                Thread.sleep(Math.max(e.retryAfter().toMillis(), 10_000L * attempt));
            }
        }
        return null;
    }

    private void compare(String id, JsonNode expected, Invoice actual) {
        Invoice a = actual != null ? actual : new Invoice(null, null, null, null, List.of(), null, null, null);
        check(id, "supplier", text(expected, "supplier"), a.supplier());
        check(id, "invoiceNumber", text(expected, "invoiceNumber"), a.invoiceNumber());
        check(id, "date", text(expected, "date"), a.date() == null ? null : a.date().toString());
        check(id, "currency", text(expected, "currency"), a.currency());
        check(id, "subtotal", number(expected, "subtotal"), a.subtotal());
        check(id, "tax", number(expected, "tax"), a.tax());
        check(id, "total", number(expected, "total"), a.total());

        JsonNode lines = expected.path("lineItems");
        check(id, "number of line items", lines.size(), a.lineItems().size());
        for (int i = 0; i < lines.size(); i++) {
            LineItem line = i < a.lineItems().size() ? a.lineItems().get(i) : new LineItem(null, null, null, null);
            check(id, "line description", text(lines.get(i), "description"), line.description());
            check(id, "line quantity", number(lines.get(i), "quantity"), line.quantity());
            check(id, "line unit price", number(lines.get(i), "unitPrice"), line.unitPrice());
            check(id, "line amount", number(lines.get(i), "amount"), line.amount());
        }
    }

    private void check(String id, String field, Object expected, Object actual) {
        boolean correct = expected instanceof BigDecimal e && actual instanceof BigDecimal a ? e.compareTo(a) == 0
                : expected instanceof String e && actual instanceof String a ? normalize(e).equals(normalize(a))
                : Objects.equals(expected, actual);
        int[] score = scores.computeIfAbsent(field, f -> new int[2]);
        score[0] += correct ? 1 : 0;
        score[1]++;
        if (!correct) {
            mistakes.add(id + ": " + field + " expected `" + expected + "`, got `" + actual + "`");
        }
    }

    /** Case and spacing do not count as mistakes. */
    private static String normalize(String s) {
        return s.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).isNull() ? null : node.path(field).asText();
    }

    private static BigDecimal number(JsonNode node, String field) {
        return node.path(field).isNull() ? null : new BigDecimal(node.path(field).asText());
    }

    private static String row(String name, int[] s) {
        return String.format(Locale.ROOT, "| %s | %d | %d | %.1f%% |%n", name, s[0], s[1], 100.0 * s[0] / s[1]);
    }
}
