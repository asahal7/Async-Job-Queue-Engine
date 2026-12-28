package com.abdimaalik.worker.extraction;

import org.springframework.stereotype.Component;

/** Placeholder until the Gemini extractor replaces it in the next stage. */
@Component
public class SimulatedExtractor implements InvoiceExtractor {

    @Override
    public String extract(String invoiceText) throws InterruptedException {
        Thread.sleep(3000);
        return "{}";
    }
}
