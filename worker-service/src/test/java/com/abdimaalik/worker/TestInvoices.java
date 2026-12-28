package com.abdimaalik.worker;

/** Model output used by integration tests. All data is invented. */
public final class TestInvoices {

    private TestInvoices() {
    }

    public static String valid() {
        return """
                {"supplier": "Larkmoor Test Supplies Ltd", "invoiceNumber": "LT-1001", "date": "2026-03-14",
                 "currency": "GBP",
                 "lineItems": [
                   {"description": "Widget", "quantity": "2", "unitPrice": "10.00", "amount": "20.00"},
                   {"description": "Gadget", "quantity": "1", "unitPrice": "5.50", "amount": "5.50"}],
                 "subtotal": "25.50", "tax": "5.10", "total": "30.60"}""";
    }
}
