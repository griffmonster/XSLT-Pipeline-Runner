package com.example.saxongui.engine;

import java.nio.file.Path;

/**
 * Input/output choices saved with a pipeline. input/output may be null (not set yet).
 * In SINGLE mode both are files; in FOLDER mode both are folders.
 */
public record RunSettings(Mode mode, Path input, Path output, boolean recursive, String outputExt) {

    public enum Mode { SINGLE, FOLDER }

    public RunSettings {
        mode = mode == null ? Mode.SINGLE : mode;
        outputExt = outputExt == null ? "" : outputExt;
    }
}
