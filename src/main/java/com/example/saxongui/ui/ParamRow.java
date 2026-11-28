package com.example.saxongui.ui;

import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;

public final class ParamRow {
    private final StringProperty name = new SimpleStringProperty("");
    private final StringProperty value = new SimpleStringProperty("");

    public ParamRow(String name, String value) {
        this.name.set(name);
        this.value.set(value);
    }

    public StringProperty nameProperty() { return name; }
    public StringProperty valueProperty() { return value; }
}
