package com.abdimaalik.worker.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.abdimaalik.worker.TestInvoices;
import com.fasterxml.jackson.core.StreamWriteFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

class InvoiceValidatorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2025-06-15T12:00:00Z"), ZoneOffset.UTC);
    private static final String TEXT = TestInvoices.textFor("unit");

    private final InvoiceValidator validator = new InvoiceValidator(CLOCK);
    private final ObjectMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
            .nodeFactory(JsonNodeFactory.withExactBigDecimals(true))
            .build();

    @Test
    void acceptsAConsistentInvoice() {
        ValidationResult result = validator.validate(TestInvoices.valid(), TEXT);

        assertThat(result.problems()).isEmpty();
        Invoice invoice = result.invoice();
        assertThat(invoice.supplier()).isEqualTo("Larkmoor Test Supplies Ltd");
        assertThat(invoice.date()).isEqualTo(LocalDate.of(2025, 3, 14));
        assertThat(invoice.lineItems()).hasSize(2);
        assertThat(invoice.total()).isEqualTo(new BigDecimal("30.60"));
    }

    // ---- unusable output -------------------------------------------------------------------

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "Sorry, I cannot help with that.", "[]", "\"text\"", "null", "{\"supplier\": \"Lark",
            "{} {}", "{\"total\":\"1\",\"total\":\"2\"}", "```json\n{}\n```"})
    void outputThatIsNotOneJsonObjectIsUnusable(String output) {
        ValidationResult result = validator.validate(output, TEXT);
        assertThat(result.invoice()).isNull();
        assertThat(result.problems()).hasSize(1);
    }

    @Test
    void hugeOutputIsRejectedBeforeParsing() {
        assertProblem(validator.validate("[".repeat(300_000), TEXT), "too long");
    }

    @Test
    void emptyObjectReportsEveryMissingField() {
        assertThat(validator.validate("{}", TEXT).problems()).containsExactlyInAnyOrder(
                "supplier is missing", "invoiceNumber is missing", "date is missing", "currency is missing",
                "lineItems is missing or empty", "subtotal is missing", "tax is missing", "total is missing");
    }

    // ---- single fields ---------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({
            "date,       14/03/2025,  not a real date",
            "date,       2025-02-30,  not a real date",
            "date,       2025-06-17,  in the future",
            "date,       1999-12-31,  before 2000",
            "currency,   Pounds,      ISO 4217",
            "currency,   gbp,         ISO 4217",
            "total,      '1,234.50',  plain decimal",
            "total,      '£30.60',    plain decimal",
            "total,      1e999999999, plain decimal",
            "total,      NaN,         plain decimal",
            "total,      30.605,      more decimal places than GBP allows",
            "tax,        -5.10,       tax is negative"
    })
    void reportsInvalidValue(String field, String value, String problem) {
        assertProblem(validateWith(o -> o.put(field, value)), problem);
    }

    @Test
    void invalidValueIsNotPassedOn() {
        ValidationResult result = validateWith(o -> o.put("date", "soon"));
        assertThat(result.invoice().date()).isNull();
        assertThat(result.invoice().supplier()).as("valid fields are kept").isNotNull();
    }

    @Test
    void wrongJsonTypesAreReported() {
        assertProblem(validateWith(o -> o.putObject("supplier").put("name", "x")), "supplier is not text");
        assertProblem(validateWith(o -> o.put("total", true)), "total is not a plain decimal");
        assertProblem(validateWith(o -> o.put("lineItems", "none")), "lineItems is missing");
        assertProblem(validateWith(o -> o.putArray("lineItems").add("x")), "lineItems[0] is not an object");
    }

    @Test
    void controlCharactersThatPostgresCannotStoreAreRejected() {
        ValidationResult result = validateWith(o -> o.put("supplier", "Lark\u0000moor"));
        assertProblem(result, "supplier contains control characters");
        assertThat(result.invoice().supplier()).isNull();
    }

    @Test
    void currencyDecidesHowManyDecimalsAreAllowed() {
        assertProblem(validateWith(o -> o.put("currency", "JPY")), "more decimal places than JPY allows");
    }

    @Test
    void jsonNumbersKeepTheirExactValue() {
        ValidationResult result = validator.validate(
                TestInvoices.valid().replace("\"30.60\"", "30.60").replace("\"5.10\"", "5.10"), TEXT);
        assertThat(result.problems()).isEmpty();
        assertThat(result.invoice().total()).isEqualTo(new BigDecimal("30.60"));
    }

    /** Jackson used to turn 100.00 into 1E+2, which the decimal check then rejected. */
    @Test
    void roundJsonNumbersAreNotTurnedIntoExponents() {
        ValidationResult result = validateWith(o -> {
            o.putArray("lineItems").addObject().put("description", "a").put("amount", new BigDecimal("100.00"));
            o.put("subtotal", new BigDecimal("100.00")).put("tax", 0).put("total", 100);
        });
        assertThat(result.problems()).isEmpty();
        assertThat(result.invoice().subtotal()).isEqualTo(new BigDecimal("100.00"));
    }

    // ---- arithmetic ------------------------------------------------------------------------

    @Test
    void lineItemsMustAddUpToTheSubtotal() {
        ValidationResult result = validateWith(o -> o.put("subtotal", "25.51").put("total", "30.61"));
        assertThat(result.problems()).containsExactly("Line items add up to 25.50 but subtotal is 25.51");
    }

    @Test
    void subtotalPlusTaxMustEqualTheTotal() {
        ValidationResult result = validateWith(o -> o.put("total", "30.61"));
        assertThat(result.problems()).containsExactly("subtotal + tax is 30.60 but total is 30.61");
    }

    @Test
    void quantityTimesUnitPriceMustMatchTheAmount() {
        ValidationResult result = validateWith(o -> ((ObjectNode) o.get("lineItems").get(0)).put("quantity", "3"));
        assertThat(result.problems())
                .containsExactly("lineItems[0]: quantity x unitPrice is 30.00 but amount is 20.00");
    }

    /** 0.1 + 0.2 is not 0.3 in floating point. With double, this correct invoice would be flagged. */
    @Test
    void decimalArithmeticIsExact() {
        ValidationResult result = validateWith(o -> {
            var items = o.putArray("lineItems");
            items.addObject().put("description", "a").put("amount", "0.10");
            items.addObject().put("description", "b").put("amount", "0.20");
            o.put("subtotal", "0.30").put("tax", "0.00").put("total", "0.3");
        });
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void discountsMayBeNegativeLines() {
        ValidationResult result = validateWith(o -> {
            var items = o.putArray("lineItems");
            items.addObject().put("description", "Chair").put("amount", "100.00");
            items.addObject().put("description", "Discount 10%").put("amount", "-10.00");
            o.put("subtotal", "90.00").put("tax", "18.00").put("total", "108.00");
        });
        assertThat(result.problems()).isEmpty();
    }

    // ---- invented values -------------------------------------------------------------------

    @Test
    void valuesThatAreNotInTheTextAreReported() {
        assertProblem(validateWith(o -> o.put("supplier", "Somebody Else Ltd")), "supplier does not appear");
        assertProblem(validateWith(o -> o.put("invoiceNumber", "LT-9999")), "invoiceNumber does not appear");
    }

    @Test
    void caseAndLineBreaksDoNotMatterWhenLookingForAValue() {
        assertThat(validator.validate(TestInvoices.valid(), "LARKMOOR TEST\n  SUPPLIES LTD\nlt-1001").problems())
                .isEmpty();
    }

    // ---- helpers ---------------------------------------------------------------------------

    private ValidationResult validateWith(Consumer<ObjectNode> change) {
        try {
            ObjectNode node = (ObjectNode) json.readTree(TestInvoices.valid());
            change.accept(node);
            return validator.validate(json.writeValueAsString(node), TEXT);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static void assertProblem(ValidationResult result, String expected) {
        assertThat(result.problems()).anyMatch(p -> p.contains(expected));
    }
}
