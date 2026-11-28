package com.example.saxongui.engine;

public record BatchResult(int total, int succeeded, int failed, boolean cancelled) {
    @Override
    public String toString() {
        return "Batch " + (cancelled ? "cancelled" : "finished") + ": " + succeeded + " succeeded, "
                + failed + " failed, " + total + " found";
    }
}
