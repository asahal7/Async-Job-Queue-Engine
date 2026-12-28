package com.abdimaalik.worker.extraction;

import java.time.Duration;

/**
 * Always returns the same invented invoice. For running the system without an API key and for system tests.
 * Only text that contains this supplier and invoice number passes validation; anything else needs review.
 */
public class StubInvoiceExtractor implements InvoiceExtractor {

    private final Duration delay;

    public StubInvoiceExtractor(Duration delay) {
        this.delay = delay;
    }

    @Override
    public String extract(String invoiceText) throws InterruptedException {
        Thread.sleep(delay);
        return """
                {"supplier": "Stub Supplies Ltd", "invoiceNumber": "STUB-1", "date": "2025-01-31", "currency": "GBP",
                 "lineItems": [{"description": "Sample item", "quantity": "2", "unitPrice": "10.00", "amount": "20.00"}],
                 "subtotal": "20.00", "tax": "4.00", "total": "24.00"}""";
    }
}
