package com.example.saxongui.ui;

import com.example.saxongui.engine.Step;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** UI model for one pipeline step. */
public final class StepRow {
    private final StringProperty xslt = new SimpleStringProperty();
    public final ObservableList<ParamRow> params = FXCollections.observableArrayList();

    public StepRow(String xsltPath) {
        xslt.set(xsltPath);
    }

    public static StepRow fromStep(Step step) {
        StepRow row = new StepRow(step.xslt().toString());
        step.params().forEach((k, v) -> row.params.add(new ParamRow(k, v)));
        return row;
    }

    public StringProperty xsltProperty() { return xslt; }

    public Step toStep() {
        Map<String, String> map = new LinkedHashMap<>();
        for (ParamRow p : params) {
            map.put(p.nameProperty().get(), p.valueProperty().get());
        }
        return new Step(Path.of(xslt.get()), map);
    }
}
