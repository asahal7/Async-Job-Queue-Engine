package com.abdimaalik.worker.validation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

/** Extracted invoice. A field is null if the model left it out or its value was not valid. */
public record Invoice(
        String supplier,
        String invoiceNumber,
        @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate date,
        String currency,
        List<LineItem> lineItems,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal subtotal,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal tax,
        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal total) {

    /** Money is written to JSON as a string, so no client reads it into a floating point number by accident. */
    public record LineItem(
            String description,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal quantity,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal unitPrice,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount) {
    }
}
