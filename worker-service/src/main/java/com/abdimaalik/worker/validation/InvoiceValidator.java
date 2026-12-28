package com.abdimaalik.worker.validation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import com.abdimaalik.worker.validation.Invoice.LineItem;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * Decides whether model output can be trusted. The output is treated like input from a stranger: it may be
 * truncated, invented, or steered by text inside the invoice. Every field is checked on its own first, then
 * the fields are checked against each other and against the original text. All arithmetic uses BigDecimal.
 *
 * Nothing is corrected here. A value is either accepted as it is or reported as a problem.
 */
public class InvoiceValidator {

    private static final int MAX_OUTPUT_CHARS = 200_000;
    private static final int MAX_LINE_ITEMS = 500;
    private static final LocalDate EARLIEST_DATE = LocalDate.of(2000, 1, 1);

    /** Plain decimals only. The length limit also blocks values like 1e999999999, which would exhaust memory. */
    private static final Pattern DECIMAL = Pattern.compile("-?\\d{1,12}(\\.\\d{1,6})?");
    /** Control characters and broken surrogates are never valid here, and PostgreSQL cannot store some of them. */
    private static final Pattern UNSAFE_CHARS = Pattern.compile("[\\p{Cntrl}\\p{Cs}]");

    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES) // otherwise 100.00 becomes 1E+2
            .build();

    public InvoiceValidator(Clock clock) {
        this.clock = clock;
    }

    public ValidationResult validate(String modelOutput, String invoiceText) {
        if (modelOutput == null || modelOutput.isBlank()) {
            return unusable("The model returned no content");
        }
        if (modelOutput.length() > MAX_OUTPUT_CHARS) {
            return unusable("The model output is too long");
        }
        JsonNode root;
        try {
            root = json.readTree(modelOutput);
        } catch (JsonProcessingException e) {
            return unusable("The model output is not valid JSON");
        }
        if (!root.isObject()) {
            return unusable("The model output is not a JSON object");
        }

        List<String> problems = new ArrayList<>();
        String supplier = text(root, "supplier", 200, problems);
        String invoiceNumber = text(root, "invoiceNumber", 100, problems);
        LocalDate date = date(root, problems);
        Currency currency = currency(root, problems);
        List<LineItem> items = lineItems(root, currency, problems);
        BigDecimal subtotal = total(root, "subtotal", currency, problems);
        BigDecimal tax = total(root, "tax", currency, problems);
        BigDecimal total = total(root, "total", currency, problems);

        checkSums(items, subtotal, tax, total, problems);
        checkAppearsInText("supplier", supplier, invoiceText, problems);
        checkAppearsInText("invoiceNumber", invoiceNumber, invoiceText, problems);

        Invoice invoice = new Invoice(supplier, invoiceNumber, date,
                currency == null ? null : currency.getCurrencyCode(), items, subtotal, tax, total);
        return new ValidationResult(invoice, List.copyOf(problems));
    }

    // ---- single fields ---------------------------------------------------------------------

    private static String text(JsonNode parent, String field, int maxLength, List<String> problems) {
        return text(parent, field, field, maxLength, problems);
    }

    private static String text(JsonNode parent, String field, String label, int maxLength, List<String> problems) {
        JsonNode node = parent.get(field);
        if (isMissing(node)) {
            problems.add(label + " is missing");
            return null;
        }
        if (!node.isTextual()) {
            problems.add(label + " is not text");
            return null;
        }
        String value = node.textValue().strip();
        if (value.length() > maxLength) {
            problems.add(label + " is longer than " + maxLength + " characters");
            return null;
        }
        if (UNSAFE_CHARS.matcher(value).find()) {
            problems.add(label + " contains control characters");
            return null;
        }
        return value;
    }

    private LocalDate date(JsonNode root, List<String> problems) {
        String value = text(root, "date", 40, problems);
        if (value == null) {
            return null;
        }
        LocalDate date;
        try {
            date = LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            problems.add("date is not a real date in the form YYYY-MM-DD");
            return null;
        }
        if (date.isBefore(EARLIEST_DATE) || date.isAfter(LocalDate.now(clock).plusDays(1))) {
            problems.add("date " + date + " is before 2000 or in the future");
        }
        return date;
    }

    private static Currency currency(JsonNode root, List<String> problems) {
        String value = text(root, "currency", 40, problems);
        if (value == null) {
            return null;
        }
        try {
            return Currency.getInstance(value);
        } catch (IllegalArgumentException e) {
            problems.add("currency is not an ISO 4217 code");
            return null;
        }
    }

    private static BigDecimal decimal(JsonNode node, String label, List<String> problems) {
        if (isMissing(node)) {
            problems.add(label + " is missing");
            return null;
        }
        String value = node.isTextual() || node.isNumber() ? node.asText().strip() : "";
        if (!DECIMAL.matcher(value).matches()) {
            problems.add(label + " is not a plain decimal number");
            return null;
        }
        return new BigDecimal(value);
    }

    /** An amount of money: a decimal with no more decimal places than the currency has. */
    private static BigDecimal money(JsonNode node, String label, Currency currency, List<String> problems) {
        BigDecimal value = decimal(node, label, problems);
        if (value != null && currency != null && currency.getDefaultFractionDigits() >= 0
                && value.stripTrailingZeros().scale() > currency.getDefaultFractionDigits()) {
            problems.add(label + " has more decimal places than " + currency.getCurrencyCode() + " allows");
        }
        return value;
    }

    private static BigDecimal total(JsonNode root, String field, Currency currency, List<String> problems) {
        BigDecimal value = money(root.get(field), field, currency, problems);
        if (value != null && value.signum() < 0) {
            problems.add(field + " is negative");
        }
        return value;
    }

    private static List<LineItem> lineItems(JsonNode root, Currency currency, List<String> problems) {
        JsonNode array = root.get("lineItems");
        if (array == null || !array.isArray() || array.isEmpty()) {
            problems.add("lineItems is missing or empty");
            return List.of();
        }
        if (array.size() > MAX_LINE_ITEMS) {
            problems.add("lineItems has more than " + MAX_LINE_ITEMS + " entries");
            return List.of();
        }
        List<LineItem> items = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            JsonNode node = array.get(i);
            String label = "lineItems[" + i + "]";
            if (!node.isObject()) {
                problems.add(label + " is not an object");
                continue;
            }
            String description = text(node, "description", label + ".description", 500, problems);
            // Many invoices only print a line amount, so quantity and unit price are optional.
            BigDecimal quantity = isMissing(node.get("quantity")) ? null
                    : decimal(node.get("quantity"), label + ".quantity", problems);
            BigDecimal unitPrice = isMissing(node.get("unitPrice")) ? null
                    : decimal(node.get("unitPrice"), label + ".unitPrice", problems);
            // May be negative: discounts are lines too.
            BigDecimal amount = money(node.get("amount"), label + ".amount", currency, problems);
            checkLine(label, quantity, unitPrice, amount, currency, problems);
            items.add(new LineItem(description, quantity, unitPrice, amount));
        }
        return List.copyOf(items);
    }

    // ---- checks across fields --------------------------------------------------------------

    private static void checkLine(String label, BigDecimal quantity, BigDecimal unitPrice, BigDecimal amount,
                                  Currency currency, List<String> problems) {
        if (quantity == null || unitPrice == null || amount == null || currency == null) {
            return;
        }
        int digits = Math.max(0, currency.getDefaultFractionDigits());
        BigDecimal expected = quantity.multiply(unitPrice).setScale(digits, RoundingMode.HALF_UP);
        // Allow one minor unit, because suppliers round line amounts in different ways.
        if (expected.subtract(amount).abs().compareTo(BigDecimal.ONE.movePointLeft(digits)) > 0) {
            problems.add(label + ": quantity x unitPrice is " + expected + " but amount is " + amount);
        }
    }

    private static void checkSums(List<LineItem> items, BigDecimal subtotal, BigDecimal tax, BigDecimal total,
                                  List<String> problems) {
        boolean allAmountsKnown = !items.isEmpty() && items.stream().map(LineItem::amount).allMatch(Objects::nonNull);
        if (allAmountsKnown && subtotal != null) {
            BigDecimal sum = items.stream().map(LineItem::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sum.compareTo(subtotal) != 0) {
                problems.add("Line items add up to " + sum + " but subtotal is " + subtotal);
            }
        }
        if (subtotal != null && tax != null && total != null && subtotal.add(tax).compareTo(total) != 0) {
            problems.add("subtotal + tax is " + subtotal.add(tax) + " but total is " + total);
        }
    }

    /** Catches invented values: these two fields are always copied from the invoice, never derived. */
    private static void checkAppearsInText(String field, String value, String invoiceText, List<String> problems) {
        if (value != null && !normalize(invoiceText).contains(normalize(value))) {
            problems.add(field + " does not appear in the invoice text");
        }
    }

    private static String normalize(String s) {
        return s.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static boolean isMissing(JsonNode node) {
        return node == null || node.isNull() || (node.isTextual() && node.textValue().isBlank());
    }

    private static ValidationResult unusable(String problem) {
        return new ValidationResult(null, List.of(problem));
    }
}
