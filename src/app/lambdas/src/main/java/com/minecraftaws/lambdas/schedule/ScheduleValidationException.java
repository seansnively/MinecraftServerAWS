package com.minecraftaws.lambdas.schedule;

import java.util.List;

/** The schedule YAML is invalid. Carries every problem found, in plain English for the operator. */
public final class ScheduleValidationException extends Exception {

    private static final long serialVersionUID = 1L;

    private final List<String> errors;

    public ScheduleValidationException(List<String> errors) {
        super("Invalid schedule:\n  - " + String.join("\n  - ", errors));
        this.errors = List.copyOf(errors);
    }

    public List<String> errors() {
        return errors;
    }
}
