package com.abdimaalik.worker.validation;

import java.util.List;

/**
 * @param invoice  the fields that passed their own checks, or null if the output was not usable at all
 * @param problems why a person should look at it; empty means the invoice is accepted
 */
public record ValidationResult(Invoice invoice, List<String> problems) {

    public boolean accepted() {
        return problems.isEmpty();
    }
}
