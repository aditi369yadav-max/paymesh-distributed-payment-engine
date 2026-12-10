package io.paymesh.simulator;

import java.util.Map;

public record Banks(Map<String, Bank> byCode) {
}
