package com.abdimaalik.api.domain;

import java.util.List;

/**
 * The extracted invoice as the worker stored it. Amounts are strings on purpose, so clients do not read
 * money into floating point numbers. A field is null if it was missing or not valid.
 */
public record InvoiceResult(
        String supplier,
        String invoiceNumber,
        String date,
        String currency,
        List<LineItem> lineItems,
        String subtotal,
        String tax,
        String total) {

    public record LineItem(String description, String quantity, String unitPrice, String amount) {
    }
}
