package com.example.saxongui.engine;

import net.sf.saxon.s9api.*;

import javax.xml.transform.stream.StreamSource;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Core Saxon-HE wrapper. No GUI code in here, so it can be reused from a CLI or tests.
 * A single transformation is simply a pipeline with one step.
 */
public final class TransformEngine {

    private final Processor processor = new Processor(false); // false = no licensed features (HE only)
    private final Consumer<String> log;

    public TransformEngine(Consumer<String> log) {
        this.log = log;
    }

    // ---------------------------------------------------------------- compile

    private XsltExecutable compile(Path xslt) throws SaxonApiException {
        XsltCompiler compiler = processor.newXsltCompiler();
        compiler.setErrorReporter(err -> {
            Location loc = err.getLocation();
            String where = loc == null ? "" : "line " + loc.getLineNumber() + ": ";
            log.accept((err.isWarning() ? "WARNING " : "ERROR ") + where + err.getMessage());
        });
        return compiler.compile(new StreamSource(xslt.toFile()));
    }

    /** Names of the global xsl:param declarations, so the GUI can pre-populate its table. */
    public List<String> declaredParameters(Path xslt) throws SaxonApiException {
        List<String> names = new ArrayList<>();
        for (QName q : compile(xslt).getGlobalParameters().keySet()) {
            names.add(q.getClarkName()); // "{namespace}local", or just "local" if no namespace
        }
        Collections.sort(names);
        return names;
    }

    /** Compile every stylesheet once; the result can be run many times (e.g. for a folder). */
    public CompiledPipeline compile(List<Step> steps) throws SaxonApiException {
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("The pipeline has no steps.");
        }
        List<XsltExecutable> execs = new ArrayList<>();
        List<Map<QName, XdmValue>> params = new ArrayList<>();
        for (Step s : steps) {
            log.accept("Compiling " + s.xslt().getFileName());
            XsltExecutable exec = compile(s.xslt());
            s.params().forEach((k, v) -> {
                if (k != null && !k.isBlank() && (v == null || v.isEmpty())) {
                    log.accept("  parameter " + k.trim() + " is blank - using the stylesheet's default");
                }
            });
            Map<QName, XdmValue> p = toSaxonParams(s.params());
            Set<QName> declared = exec.getGlobalParameters().keySet();
            // Saxon silently ignores parameters the stylesheet doesn't declare, so say so in the log
            p.forEach((q, v) -> log.accept(declared.contains(q)
                    ? "  parameter " + q.getClarkName() + " = '" + v.itemAt(0).getStringValue() + "'"
                    : "  WARNING: parameter '" + q.getClarkName() + "' is not declared in "
                      + s.xslt().getFileName() + " and will be ignored"));
            execs.add(exec);
            params.add(p);
        }
        return new CompiledPipeline(execs, params);
    }

    private static Map<QName, XdmValue> toSaxonParams(Map<String, String> raw) {
        Map<QName, XdmValue> map = new LinkedHashMap<>();
        raw.forEach((name, value) -> {
            // A blank value means "not set": don't override the stylesheet's own default with ""
            if (name != null && !name.isBlank() && value != null && !value.isEmpty()) {
                map.put(QName.fromClarkName(name.trim()), new XdmAtomicValue(value == null ? "" : value));
            }
        });
        return map;
    }

    // ---------------------------------------------------------------- run

    /** A compiled pipeline. XsltExecutable is thread-safe; transformers are created per run. */
    public final class CompiledPipeline {
        private final List<XsltExecutable> execs;
        private final List<Map<QName, XdmValue>> params;

        private CompiledPipeline(List<XsltExecutable> execs, List<Map<QName, XdmValue>> params) {
            this.execs = execs;
            this.params = params;
        }

        /** Run all steps on one file. Intermediate results stay in memory. */
        public void run(Path input, Path output) throws SaxonApiException, IOException {
            XdmValue current = processor.newDocumentBuilder().build(input.toFile());

            for (int i = 0; i < execs.size(); i++) {
                Xslt30Transformer t = execs.get(i).load30();
                t.setMessageListener((content, code, terminate, loc) ->
                        log.accept("xsl:message: " + content.getStringValue()));
                // Lets xsl:result-document and current-output-uri() resolve relative to the real output file
                t.setBaseOutputURI(output.toAbsolutePath().toUri().toString());
                t.setStylesheetParameters(params.get(i));
                // Without this, global variables/params that use "/" or key() fail with
                // "the context item is absent". Must come after the parameters are set.
                if (current instanceof XdmItem item) {
                    t.setGlobalContextItem(item);
                }

                if (i < execs.size() - 1) {
                    current = t.applyTemplates(current);
                } else {
                    writeFinal(t, current, output);
                }
            }
        }

        private void writeFinal(Xslt30Transformer t, XdmValue input, Path output)
                throws SaxonApiException, IOException {
            if (output.getParent() != null) {
                Files.createDirectories(output.getParent());
            }
            // Write to a temp file so a failed transform never leaves a half-written output.
            Path tmp = output.resolveSibling(output.getFileName() + ".tmp");
            try (OutputStream os = Files.newOutputStream(tmp)) {
                Serializer serializer = t.newSerializer(os); // honours the stylesheet's xsl:output
                t.applyTemplates(input, serializer);
            } catch (SaxonApiException | IOException | RuntimeException e) {
                Files.deleteIfExists(tmp);
                throw e;
            }
            Files.move(tmp, output, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ---------------------------------------------------------------- batch

    /**
     * Apply a pipeline to every *.xml file in a folder.
     *
     * @param outExt   output extension including the dot (e.g. ".html"), or blank to keep ".xml"
     * @param progress called with (done, total) after each file
     */
    public BatchResult runBatch(CompiledPipeline pipeline, Path inDir, Path outDir, boolean recursive,
                                String outExt, BooleanSupplier cancelled,
                                BiConsumer<Integer, Integer> progress) throws IOException {
        Path out = outDir.toAbsolutePath().normalize();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(inDir, recursive ? Integer.MAX_VALUE : 1)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".xml"))
                    .filter(p -> !p.toAbsolutePath().normalize().startsWith(out)) // skip our own output
                    .sorted()
                    .toList();
        }

        int ok = 0, failed = 0, done = 0;
        for (Path file : files) {
            if (cancelled.getAsBoolean()) {
                return new BatchResult(files.size(), ok, failed, true);
            }
            Path target = out.resolve(inDir.relativize(file).toString());
            if (outExt != null && !outExt.isBlank()) {
                String name = target.getFileName().toString();
                int dot = name.lastIndexOf('.');
                target = target.resolveSibling((dot > 0 ? name.substring(0, dot) : name) + outExt);
            }
            try {
                pipeline.run(file, target);
                ok++;
                log.accept("OK    " + inDir.relativize(file));
            } catch (Exception e) {
                failed++;
                log.accept("FAIL  " + inDir.relativize(file) + " - " + e.getMessage());
            }
            progress.accept(++done, files.size());
        }
        return new BatchResult(files.size(), ok, failed, false);
    }
}
