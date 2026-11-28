package com.example.saxongui.engine;

import java.nio.file.Path;
import java.util.Map;

/** One stylesheet in a pipeline plus its parameters (name -> string value). */
public record Step(Path xslt, Map<String, String> params) {
}
