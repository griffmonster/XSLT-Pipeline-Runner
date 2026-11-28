package com.example.saxongui.ui;

import com.example.saxongui.engine.BatchResult;
import com.example.saxongui.engine.PipelineDefinition;
import com.example.saxongui.engine.PipelineIO;
import com.example.saxongui.engine.RunSettings;
import com.example.saxongui.engine.Step;
import com.example.saxongui.engine.TransformEngine;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

public class MainApp extends Application {

    private final TextArea logArea = new TextArea();
    private final TransformEngine engine = new TransformEngine(this::log);
    private final ObservableList<StepRow> steps = FXCollections.observableArrayList();

    private final RadioButton singleMode = new RadioButton("Single XML file");
    private final RadioButton folderMode = new RadioButton("Folder of XML files");
    private final TextField inputField = new TextField();
    private final TextField outputField = new TextField();
    private final CheckBox recursive = new CheckBox("Include subfolders");
    private final TextField outExt = new TextField();
    private final Button runBtn = new Button("Run");
    private final Button cancelBtn = new Button("Cancel");
    private final ProgressBar progress = new ProgressBar(0);

    private static final String FMT_NATIVE = "Pipeline XML (native, can be re-imported)";
    private static final String FMT_XPROC = "XProc 3.0 (.xpl)";
    private static final String FMT_ANT = "Ant build file";

    private Stage stage;
    private Task<String> currentTask;

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        // Show unexpected UI errors in the log pane (and the console) instead of failing silently
        Thread.currentThread().setUncaughtExceptionHandler((t, ex) -> reportError("Unexpected error", ex));
        BorderPane root = new BorderPane();
        root.setPadding(new Insets(10));
        root.setTop(buildIoPane());
        root.setCenter(buildPipelinePane());
        root.setBottom(buildRunPane());
        stage.setScene(new Scene(root, 900, 700));
        stage.setTitle("XSLT Pipeline Runner");
        stage.show();
    }

    // ------------------------------------------------------------ input / output

    private Node buildIoPane() {
        ToggleGroup group = new ToggleGroup();
        singleMode.setToggleGroup(group);
        folderMode.setToggleGroup(group);
        singleMode.setSelected(true);
        group.selectedToggleProperty().addListener((o, a, b) -> {
            inputField.clear();
            outputField.clear();
            recursive.setDisable(singleMode.isSelected());
            outExt.setDisable(singleMode.isSelected());
        });
        recursive.setDisable(true);
        outExt.setDisable(true);
        outExt.setPromptText("e.g. .html (blank = keep .xml)");

        Button inBrowse = new Button("Browse…");
        inBrowse.setOnAction(e -> {
            File f = singleMode.isSelected()
                    ? xmlChooser("Select XML file").showOpenDialog(stage)
                    : new DirectoryChooser().showDialog(stage);
            if (f != null) inputField.setText(f.getAbsolutePath());
        });
        Button outBrowse = new Button("Browse…");
        outBrowse.setOnAction(e -> {
            File f = singleMode.isSelected()
                    ? xmlChooser("Save output as").showSaveDialog(stage)
                    : new DirectoryChooser().showDialog(stage);
            if (f != null) outputField.setText(f.getAbsolutePath());
        });

        GridPane g = new GridPane();
        g.setHgap(8);
        g.setVgap(8);
        g.setPadding(new Insets(0, 0, 10, 0));
        g.add(new HBox(15, singleMode, folderMode), 0, 0, 3, 1);
        g.add(new Label("Input:"), 0, 1);
        g.add(inputField, 1, 1);
        g.add(inBrowse, 2, 1);
        g.add(new Label("Output:"), 0, 2);
        g.add(outputField, 1, 2);
        g.add(outBrowse, 2, 2);
        g.add(new HBox(15, recursive, new Label("Output extension:"), outExt), 1, 3);
        GridPane.setHgrow(inputField, Priority.ALWAYS);
        GridPane.setHgrow(outputField, Priority.ALWAYS);
        return g;
    }

    private FileChooser xmlChooser(String title) {
        FileChooser fc = new FileChooser();
        fc.setTitle(title);
        return fc;
    }

    // ------------------------------------------------------------ pipeline

    private Node buildPipelinePane() {
        TableView<StepRow> table = new TableView<>(steps);
        table.setPlaceholder(new Label("Add one or more XSLT files. One step = a simple transform."));
        TableColumn<StepRow, String> xsltCol = new TableColumn<>("XSLT (runs top to bottom)");
        xsltCol.setCellValueFactory(c -> c.getValue().xsltProperty());
        xsltCol.setPrefWidth(600);
        TableColumn<StepRow, String> paramCol = new TableColumn<>("Parameters");
        paramCol.setCellValueFactory(c -> Bindings.createStringBinding(
                () -> c.getValue().params.size() + " set", c.getValue().params));
        table.getColumns().addAll(List.of(xsltCol, paramCol));

        Button add = new Button("Add XSLT…");
        add.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("Select XSLT file(s)");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("XSLT", "*.xsl", "*.xslt"));
            List<File> files = fc.showOpenMultipleDialog(stage);
            if (files != null) files.forEach(f -> steps.add(new StepRow(f.getAbsolutePath())));
        });
        Button remove = new Button("Remove");
        remove.setOnAction(e -> {
            StepRow s = table.getSelectionModel().getSelectedItem();
            if (s != null) steps.remove(s);
        });
        Button up = new Button("Move up");
        up.setOnAction(e -> move(table, -1));
        Button down = new Button("Move down");
        down.setOnAction(e -> move(table, 1));
        Button params = new Button("Parameters…");
        params.setOnAction(e -> {
            StepRow s = table.getSelectionModel().getSelectedItem();
            if (s == null && steps.size() == 1) s = steps.get(0); // only one step: no need to select it
            if (s == null) {
                new Alert(Alert.AlertType.INFORMATION, "Click a step in the table first.").showAndWait();
                return;
            }
            try {
                editParams(s);
            } catch (RuntimeException ex) {
                reportError("Could not open the parameters dialog", ex);
            }
        });
        Button imp = new Button("Import pipeline…");
        imp.setOnAction(e -> importPipeline());
        Button exp = new Button("Export pipeline…");
        exp.setOnAction(e -> exportPipeline());

        VBox buttons = new VBox(8, add, remove, up, down, params, new Separator(), imp, exp);
        for (var n : buttons.getChildren()) if (n instanceof Button b) b.setMaxWidth(Double.MAX_VALUE);
        buttons.setPadding(new Insets(0, 0, 0, 10));

        BorderPane pane = new BorderPane(table);
        pane.setRight(buttons);
        return pane;
    }

    private void move(TableView<StepRow> table, int delta) {
        int i = table.getSelectionModel().getSelectedIndex();
        int j = i + delta;
        if (i < 0 || j < 0 || j >= steps.size()) return;
        StepRow s = steps.remove(i);
        steps.add(j, s);
        table.getSelectionModel().select(j);
    }

    /**
     * A cell that is always a text box bound to the row's property, so every keystroke is kept.
     * (The stock editable cells discard the text unless Enter is pressed.)
     */
    private static TableCell<ParamRow, String> editableCell(Function<ParamRow, StringProperty> accessor) {
        return new TableCell<>() {
            private final TextField field = new TextField();
            private StringProperty bound;

            {
                setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            }

            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                int idx = getIndex();
                ParamRow row = (getTableView() != null && idx >= 0 && idx < getTableView().getItems().size())
                        ? getTableView().getItems().get(idx) : null;
                if (empty || row == null) {
                    if (bound != null) {
                        field.textProperty().unbindBidirectional(bound);
                        bound = null;
                    }
                    setGraphic(null);
                    return;
                }
                StringProperty prop = accessor.apply(row);
                if (prop != bound) {
                    if (bound != null) field.textProperty().unbindBidirectional(bound);
                    field.textProperty().bindBidirectional(prop); // field takes the property's value
                    bound = prop;
                }
                setGraphic(field);
            }
        };
    }

    private void editParams(StepRow row) {
        TableView<ParamRow> t = new TableView<>(row.params);
        t.setEditable(true);
        TableColumn<ParamRow, String> n = new TableColumn<>("Name  ({namespace}local if namespaced)");
        n.setCellValueFactory(c -> c.getValue().nameProperty());
        n.setCellFactory(col -> editableCell(ParamRow::nameProperty));
        n.setPrefWidth(250);
        TableColumn<ParamRow, String> v = new TableColumn<>("Value  (blank = use the stylesheet's default)");
        v.setCellValueFactory(c -> c.getValue().valueProperty());
        v.setCellFactory(col -> editableCell(ParamRow::valueProperty));
        v.setPrefWidth(250);
        t.getColumns().addAll(List.of(n, v));

        Button add = new Button("Add");
        add.setOnAction(e -> row.params.add(new ParamRow("name", "")));
        Button del = new Button("Remove");
        del.setOnAction(e -> {
            ParamRow p = t.getSelectionModel().getSelectedItem();
            if (p != null) row.params.remove(p);
        });
        Button load = new Button("Load from stylesheet");
        load.setOnAction(e -> {
            try {
                for (String name : engine.declaredParameters(Path.of(row.xsltProperty().get()))) {
                    boolean exists = row.params.stream().anyMatch(p -> p.nameProperty().get().equals(name));
                    if (!exists) row.params.add(new ParamRow(name, ""));
                }
            } catch (Exception ex) {
                log("Could not read parameters: " + ex.getMessage());
            }
        });

        Dialog<Void> d = new Dialog<>();
        d.initOwner(stage);
        d.setTitle("Parameters - " + Path.of(row.xsltProperty().get()).getFileName());
        d.getDialogPane().setContent(new VBox(8, new HBox(8, add, del, load), t));
        d.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        d.showAndWait();
    }

    // ------------------------------------------------------------ import / export

    private void importPipeline() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Import pipeline");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Pipeline files (native, XProc, Ant)", "*.xml", "*.xpl"));
        File f = fc.showOpenDialog(stage);
        if (f == null) return;
        try {
            PipelineDefinition def = PipelineIO.read(f.toPath());
            steps.clear();
            for (Step s : def.steps()) {
                if (!Files.exists(s.xslt())) log("WARNING: stylesheet not found: " + s.xslt());
                steps.add(StepRow.fromStep(s));
            }
            log("Imported " + def.steps().size() + " step(s) from " + f.getName());
            if (def.settings() != null) {
                applySettings(def.settings());
                log("Restored input/output settings.");
            }
        } catch (IOException ex) {
            log("Import failed: " + ex.getMessage());
            new Alert(Alert.AlertType.ERROR, ex.getMessage()).showAndWait();
        }
    }

    /** Current input/output fields as saved settings, or null if nothing has been entered. */
    private RunSettings currentSettings() {
        String in = inputField.getText().trim();
        String out = outputField.getText().trim();
        if (in.isEmpty() && out.isEmpty()) return null;
        return new RunSettings(
                folderMode.isSelected() ? RunSettings.Mode.FOLDER : RunSettings.Mode.SINGLE,
                in.isEmpty() ? null : Path.of(in),
                out.isEmpty() ? null : Path.of(out),
                recursive.isSelected(),
                outExt.getText().trim());
    }

    private void applySettings(RunSettings rs) {
        // Switching mode clears the fields (see the toggle listener), so set the mode first.
        (rs.mode() == RunSettings.Mode.FOLDER ? folderMode : singleMode).setSelected(true);
        inputField.setText(rs.input() == null ? "" : rs.input().toString());
        outputField.setText(rs.output() == null ? "" : rs.output().toString());
        recursive.setSelected(rs.recursive());
        outExt.setText(rs.outputExt());
    }

    private void exportPipeline() {
        if (steps.isEmpty()) {
            new Alert(Alert.AlertType.WARNING, "Add at least one XSLT first.").showAndWait();
            return;
        }
        ChoiceDialog<String> choice = new ChoiceDialog<>(FMT_NATIVE, FMT_NATIVE, FMT_XPROC, FMT_ANT);
        choice.setTitle("Export pipeline");
        choice.setHeaderText("Choose an export format");
        String fmt = choice.showAndWait().orElse(null);
        if (fmt == null) return;

        FileChooser fc = new FileChooser();
        fc.setTitle("Export pipeline");
        fc.setInitialFileName(fmt.equals(FMT_XPROC) ? "pipeline.xpl" : fmt.equals(FMT_ANT) ? "build.xml" : "pipeline.xml");
        File f = fc.showSaveDialog(stage);
        if (f == null) return;

        String name = f.getName().replaceFirst("\\.[^.]*$", "");
        PipelineDefinition def = new PipelineDefinition(name, steps.stream().map(StepRow::toStep).toList(),
                currentSettings());
        try {
            if (fmt.equals(FMT_XPROC)) PipelineIO.writeXProc(def, f.toPath());
            else if (fmt.equals(FMT_ANT)) PipelineIO.writeAnt(def, f.toPath());
            else PipelineIO.writeNative(def, f.toPath());
            log("Exported to " + f.getAbsolutePath());
        } catch (IOException ex) {
            log("Export failed: " + ex.getMessage());
            new Alert(Alert.AlertType.ERROR, ex.getMessage()).showAndWait();
        }
    }

    // ------------------------------------------------------------ run + log

    private Node buildRunPane() {
        cancelBtn.setDisable(true);
        runBtn.setOnAction(e -> run());
        cancelBtn.setOnAction(e -> {
            if (currentTask != null) currentTask.cancel();
        });
        progress.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(progress, Priority.ALWAYS);
        logArea.setEditable(false);
        logArea.setPrefRowCount(10);
        VBox box = new VBox(8, new HBox(8, runBtn, cancelBtn, progress), logArea);
        box.setPadding(new Insets(10, 0, 0, 0));
        return box;
    }

    private void run() {
        if (steps.isEmpty() || inputField.getText().isBlank() || outputField.getText().isBlank()) {
            new Alert(Alert.AlertType.WARNING, "Choose an input, an output and at least one XSLT.").showAndWait();
            return;
        }
        Path in = Path.of(inputField.getText());
        Path out = Path.of(outputField.getText());
        boolean folder = folderMode.isSelected();
        boolean rec = recursive.isSelected();
        String ext = outExt.getText();
        List<Step> model = steps.stream().map(StepRow::toStep).toList();

        Task<String> task = new Task<>() {
            @Override
            protected String call() throws Exception {
                var pipeline = engine.compile(model);
                if (!folder) {
                    pipeline.run(in, out);
                    updateProgress(1, 1);
                    return "Wrote " + out;
                }
                BatchResult r = engine.runBatch(pipeline, in, out, rec, ext, this::isCancelled,
                        (done, total) -> updateProgress(done, total));
                return r.toString();
            }
        };
        currentTask = task;
        progress.progressProperty().bind(task.progressProperty());
        setRunning(true);
        task.setOnSucceeded(e -> finish(task.getValue()));
        task.setOnFailed(e -> finish("FAILED: " + task.getException().getMessage()));
        task.setOnCancelled(e -> finish("Cancelled."));
        Thread t = new Thread(task, "transform");
        t.setDaemon(true);
        t.start();
    }

    private void finish(String message) {
        progress.progressProperty().unbind();
        log(message);
        setRunning(false);
    }

    private void setRunning(boolean running) {
        runBtn.setDisable(running);
        cancelBtn.setDisable(!running);
    }

    private void log(String message) {
        Platform.runLater(() -> logArea.appendText(message + "\n"));
    }

    private void reportError(String what, Throwable ex) {
        ex.printStackTrace();
        StackTraceElement[] st = ex.getStackTrace();
        log(what + ": " + ex + (st.length > 0 ? "  at " + st[0] : ""));
    }

    private void todo(String what) {
        new Alert(Alert.AlertType.INFORMATION, what + " is not implemented yet.").showAndWait();
    }
}
