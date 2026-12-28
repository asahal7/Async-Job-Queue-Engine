package com.abdimaalik.worker.extraction;

/** Turns raw invoice text into JSON. The result is untrusted: callers must validate it. */
public interface InvoiceExtractor {

    /**
     * @throws TransientExtractionException if trying again later may help (timeout, rate limit, 5xx)
     * @throws PermanentExtractionException if trying again cannot help (bad request, bad API key)
     * @throws InterruptedException         if the worker is shutting down
     */
    String extract(String invoiceText) throws InterruptedException;
}
