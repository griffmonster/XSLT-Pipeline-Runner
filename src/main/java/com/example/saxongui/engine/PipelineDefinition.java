package com.example.saxongui.engine;

import java.util.List;

/** An ordered list of XSLT steps with a display name and optional saved run settings. */
public record PipelineDefinition(String name, List<Step> steps, RunSettings settings) {

    public PipelineDefinition {
        name = (name == null || name.isBlank()) ? "pipeline" : name;
        steps = List.copyOf(steps);
    }

    /** Pipeline without saved input/output settings. */
    public PipelineDefinition(String name, List<Step> steps) {
        this(name, steps, null);
    }
}
