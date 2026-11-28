package com.example.saxongui.engine;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Import/export of pipelines. Uses only JDK XML APIs.
 * <ul>
 *   <li>Native format: read + write (round-trips everything).</li>
 *   <li>XProc 3.0 (.xpl) and Apache Ant build files: write, and read back the subset written here.</li>
 * </ul>
 * XSLT paths are stored relative to the pipeline file so a folder can be moved or shared.
 */
public final class PipelineIO {

    public static final String NS = "https://example.com/saxon-gui/pipeline"; // change to your own URI
    private static final String XPROC_NS = "http://www.w3.org/ns/xproc";

    private PipelineIO() {
    }

    // ================================================================ native

    public static void writeNative(PipelineDefinition def, Path file) throws IOException {
        Path base = baseDir(file);
        write(file, "", NS, x -> {
            x.open("xslt-pipeline", "version", "1.0", "name", def.name());
            writeSettings(x, def.settings(), base);
            for (Step s : def.steps()) {
                if (s.params().isEmpty()) {
                    x.leaf("step", "xslt", ref(base, s.xslt()));
                } else {
                    x.open("step", "xslt", ref(base, s.xslt()));
                    s.params().forEach((k, v) -> x.leaf("param", "name", k, "value", v));
                    x.close();
                }
            }
            x.close();
        });
    }

    // ================================================================ read (format auto-detected)

    /**
     * Reads a native pipeline, an XProc 3.0 pipeline or an Ant build file.
     * XProc and Ant files must use the subset this app generates; anything else is rejected
     * with a clear message rather than being silently misread.
     */
    public static PipelineDefinition read(Path file) throws IOException {
        try {
            Element root = parse(file).getDocumentElement();
            Path base = baseDir(file);
            String ns = root.getNamespaceURI();
            String local = root.getLocalName();
            if (NS.equals(ns) && "xslt-pipeline".equals(local)) {
                return readNativeRoot(root, base);
            }
            if (XPROC_NS.equals(ns) && "declare-step".equals(local)) {
                return readXProcRoot(root, base, stem(file));
            }
            if (ns == null && "project".equals(local)) {
                return readAntRoot(root, base);
            }
            throw new IOException("Unrecognised pipeline file. Expected a Saxon GUI pipeline, an XProc 3.0 "
                    + "pipeline or an Ant build file exported by this app.");
        } catch (InvalidPathException | URISyntaxException e) {
            throw new IOException("Bad path in pipeline file: " + e.getMessage(), e);
        }
    }

    private static Document parse(Path file) throws IOException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); // no XXE
            return f.newDocumentBuilder().parse(file.toFile());
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Could not read pipeline: " + e.getMessage(), e);
        }
    }

    private static String stem(Path file) {
        return file.getFileName().toString().replaceFirst("\\.[^.]*$", "");
    }

    private static PipelineDefinition readNativeRoot(Element root, Path base) throws IOException {
        List<Step> steps = new ArrayList<>();
        for (Element se : children(root, NS, "step")) {
            String xslt = se.getAttribute("xslt");
            if (xslt.isBlank()) {
                throw new IOException("A <step> element has no xslt attribute.");
            }
            Map<String, String> params = new LinkedHashMap<>();
            for (Element pe : children(se, NS, "param")) {
                params.put(pe.getAttribute("name"), pe.getAttribute("value"));
            }
            steps.add(new Step(base.resolve(xslt).normalize(), params));
        }
        return new PipelineDefinition(root.getAttribute("name"), steps, readSettings(root, base));
    }

    // ---- XProc subset: p:declare-step containing p:xslt steps with a stylesheet href and parameters map

    private static final Pattern MAP_ENTRY = Pattern.compile(
            "QName\\('((?:[^']|'')*)',\\s*'((?:[^']|'')*)'\\)\\s*:\\s*'((?:[^']|'')*)'");

    private static PipelineDefinition readXProcRoot(Element root, Path base, String pipelineName)
            throws IOException, URISyntaxException {
        List<Step> steps = new ArrayList<>();
        for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element e)) continue;
            String local = e.getLocalName();
            if (XPROC_NS.equals(e.getNamespaceURI()) && ("input".equals(local) || "output".equals(local))) continue;
            if (!XPROC_NS.equals(e.getNamespaceURI()) || !"xslt".equals(local)) {
                throw new IOException("Unsupported XProc content <" + e.getTagName()
                        + ">. Only XProc files exported by this app can be imported.");
            }
            String href = null;
            Map<String, String> params = new LinkedHashMap<>();
            for (Element w : children(e, XPROC_NS, "with-input")) {
                if (!"stylesheet".equals(w.getAttribute("port"))) {
                    throw new IOException("Unsupported p:with-input port '" + w.getAttribute("port") + "'.");
                }
                href = w.getAttribute("href");
            }
            if (href == null || href.isBlank()) {
                throw new IOException("A p:xslt step has no stylesheet href.");
            }
            for (Element o : children(e, XPROC_NS, "with-option")) {
                if (!"parameters".equals(o.getAttribute("name"))) {
                    throw new IOException("Unsupported p:xslt option '" + o.getAttribute("name") + "'.");
                }
                parseParamMap(o.getAttribute("select"), params);
            }
            URI uri = new URI(href);
            Path xslt = uri.isAbsolute() ? Path.of(uri) : base.resolve(Path.of(uri.getPath())).normalize();
            steps.add(new Step(xslt, params));
        }
        if (steps.isEmpty()) {
            throw new IOException("No p:xslt steps found.");
        }
        return new PipelineDefinition(pipelineName, steps, null);
    }

    private static void parseParamMap(String select, Map<String, String> out) throws IOException {
        Matcher m = MAP_ENTRY.matcher(select);
        while (m.find()) {
            String ns = unquote(m.group(1));
            String local = unquote(m.group(2));
            out.put(ns.isEmpty() ? local : "{" + ns + "}" + local, unquote(m.group(3)));
        }
        String rest = MAP_ENTRY.matcher(select).replaceAll("").replaceAll("[\\s,]", "");
        if (!rest.equals("map{}")) {
            throw new IOException("Unsupported parameters expression: " + select);
        }
    }

    private static String unquote(String s) {
        return s.replace("''", "'");
    }

    // ---- Ant subset: properties + one target containing chained <xslt> tasks

    private static PipelineDefinition readAntRoot(Element root, Path base) throws IOException {
        Element target = null;
        for (Element t : children(root, null, "target")) {
            if (target == null || "run".equals(t.getAttribute("name"))) target = t;
        }
        if (target == null) {
            throw new IOException("The Ant file has no <target>.");
        }
        List<Step> steps = new ArrayList<>();
        for (Element x : children(target, null, "xslt")) {
            String style = x.getAttribute("style");
            if (style.isBlank()) {
                throw new IOException("An <xslt> task has no style attribute.");
            }
            Map<String, String> params = new LinkedHashMap<>();
            for (Element p : children(x, null, "param")) {
                params.put(p.getAttribute("name"), antUnesc(p.getAttribute("expression")));
            }
            steps.add(new Step(base.resolve(antUnesc(style)).normalize(), params));
        }
        if (steps.isEmpty()) {
            throw new IOException("No <xslt> tasks found in target '" + target.getAttribute("name") + "'.");
        }
        Map<String, String> props = new LinkedHashMap<>();
        for (Element p : children(root, null, "property")) {
            props.put(p.getAttribute("name"), p.getAttribute("value"));
        }
        return new PipelineDefinition(root.getAttribute("name"), steps, antSettings(props, base));
    }

    /** Folder settings are restored only when they differ from the generic defaults we write. */
    private static RunSettings antSettings(Map<String, String> props, Path base) {
        String in = props.getOrDefault("input.dir", "input");
        String out = props.getOrDefault("output.dir", "output");
        String ext = props.getOrDefault("output.ext", ".xml");
        String includes = props.getOrDefault("input.includes", "**/*.xml");
        if (in.equals("input") && out.equals("output") && ext.equals(".xml") && includes.equals("**/*.xml")) {
            return null;
        }
        return new RunSettings(RunSettings.Mode.FOLDER,
                base.resolve(antUnesc(in)).normalize(), base.resolve(antUnesc(out)).normalize(),
                !includes.equals("*.xml"), ext.equals(".xml") ? "" : antUnesc(ext));
    }

    private static String antUnesc(String s) {
        return s.replace("$$", "$");
    }

    /** Writes <input> and <output>; paths are relative to the pipeline file. Omitted if no settings. */
    private static void writeSettings(Xml x, RunSettings rs, Path base) {
        if (rs == null) return;
        boolean folder = rs.mode() == RunSettings.Mode.FOLDER;
        List<String> in = new ArrayList<>(List.of("type", folder ? "folder" : "file"));
        if (rs.input() != null) in.addAll(List.of("path", ref(base, rs.input())));
        if (folder && rs.recursive()) in.addAll(List.of("recursive", "true"));
        x.leaf("input", in.toArray(new String[0]));

        List<String> out = new ArrayList<>();
        if (rs.output() != null) out.addAll(List.of("path", ref(base, rs.output())));
        if (!rs.outputExt().isBlank()) out.addAll(List.of("extension", rs.outputExt()));
        x.leaf("output", out.toArray(new String[0]));
    }

    private static RunSettings readSettings(Element root, Path base) {
        List<Element> in = children(root, NS, "input");
        List<Element> out = children(root, NS, "output");
        if (in.isEmpty() && out.isEmpty()) return null; // older files: leave the GUI as it is
        RunSettings.Mode mode = RunSettings.Mode.SINGLE;
        Path input = null, output = null;
        boolean recursive = false;
        String ext = "";
        if (!in.isEmpty()) {
            Element e = in.get(0);
            if ("folder".equals(e.getAttribute("type"))) mode = RunSettings.Mode.FOLDER;
            input = pathAttr(base, e);
            recursive = "true".equals(e.getAttribute("recursive"));
        }
        if (!out.isEmpty()) {
            Element e = out.get(0);
            output = pathAttr(base, e);
            ext = e.getAttribute("extension");
        }
        return new RunSettings(mode, input, output, recursive, ext);
    }

    private static Path pathAttr(Path base, Element e) {
        String p = e.getAttribute("path");
        return p.isBlank() ? null : base.resolve(p).normalize();
    }

    private static List<Element> children(Element parent, String ns, String localName) {
        List<Element> out = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && Objects.equals(ns, e.getNamespaceURI()) && localName.equals(e.getLocalName())) {
                out.add(e);
            }
        }
        return out;
    }

    // ================================================================ XProc 3.0

    /** One p:xslt per step; each step's result feeds the next through the implicit primary port. */
    public static void writeXProc(PipelineDefinition def, Path file) throws IOException {
        Path base = baseDir(file);
        write(file, "p", XPROC_NS, x -> {
            x.open("declare-step", "version", "3.0");
            x.comment(" Generated by Saxon GUI. Processes one document; run it once per file for folders. ");
            x.leaf("input", "port", "source", "primary", "true");
            x.leaf("output", "port", "result", "primary", "true");
            int n = 1;
            for (Step s : def.steps()) {
                x.open("xslt", "name", "step" + n++);
                x.leaf("with-input", "port", "stylesheet", "href", uriRef(base, s.xslt()));
                if (!s.params().isEmpty()) {
                    x.leaf("with-option", "name", "parameters", "select", xpathMap(s.params()));
                }
                x.close();
            }
            x.close();
        });
    }

    /** Builds map{ QName('ns','local') : 'value', ... } - XProc 3.0 expects QName keys. */
    private static String xpathMap(Map<String, String> params) {
        List<String> entries = new ArrayList<>();
        params.forEach((name, value) -> {
            if (name == null || name.isBlank()) return;
            String ns = "", local = name.trim();
            if (local.startsWith("{") && local.contains("}")) {
                ns = local.substring(1, local.indexOf('}'));
                local = local.substring(local.indexOf('}') + 1);
            }
            entries.add("QName('" + lit(ns) + "', '" + lit(local) + "') : '" + lit(value) + "'");
        });
        return "map{ " + String.join(", ", entries) + " }";
    }

    private static String lit(String s) {
        return (s == null ? "" : s).replace("'", "''");
    }

    // ================================================================ Ant

    /**
     * Ant build file using the built-in xslt task with Saxon's TransformerFactory.
     * Steps are chained through directories under ${work.dir}; the last writes to ${output.dir}.
     */
    public static void writeAnt(PipelineDefinition def, Path file) throws IOException {
        Path base = baseDir(file);
        List<Step> steps = def.steps();
        RunSettings rs = def.settings();
        boolean folder = rs != null && rs.mode() == RunSettings.Mode.FOLDER;
        String inDir = folder && rs.input() != null ? antEsc(ref(base, rs.input())) : "input";
        String outDir = folder && rs.output() != null ? antEsc(ref(base, rs.output())) : "output";
        String outExt = folder && !rs.outputExt().isBlank() ? antEsc(rs.outputExt()) : ".xml";
        String inIncludes = folder && rs.recursive() || !folder ? "**/*.xml" : "*.xml";
        write(file, "", "", x -> {
            x.open("project", "name", def.name().replaceAll("\\s+", "-"), "default", "run", "basedir", ".");
            x.comment(" Generated by Saxon GUI. Put Saxon-HE and xmlresolver jars in ${saxon.lib}. ");
            x.comment(" Usage: ant -Dinput.dir=in -Doutput.dir=out [-Doutput.ext=.html] ");
            x.leaf("property", "name", "input.dir", "value", inDir);
            x.leaf("property", "name", "input.includes", "value", inIncludes);
            x.leaf("property", "name", "output.dir", "value", outDir);
            x.leaf("property", "name", "output.ext", "value", outExt);
            x.leaf("property", "name", "work.dir", "value", "build/work");
            x.leaf("property", "name", "saxon.lib", "value", "lib");
            x.open("path", "id", "saxon.cp");
            x.leaf("fileset", "dir", "${saxon.lib}", "includes", "*.jar");
            x.close();

            x.open("target", "name", "run");
            x.leaf("mkdir", "dir", "${output.dir}");
            for (int i = 0; i < steps.size(); i++) {
                boolean last = i == steps.size() - 1;
                Step s = steps.get(i);
                String in = i == 0 ? "${input.dir}" : "${work.dir}/step" + i;
                String out = last ? "${output.dir}" : "${work.dir}/step" + (i + 1);
                if (!last) x.leaf("mkdir", "dir", out);
                x.open("xslt", "basedir", in, "destdir", out, "style", antEsc(ref(base, s.xslt())),
                        "includes", i == 0 ? "${input.includes}" : "**/*.xml", "extension", last ? "${output.ext}" : ".xml",
                        "classpathref", "saxon.cp", "force", "true");
                x.leaf("factory", "name", "net.sf.saxon.TransformerFactoryImpl");
                s.params().forEach((k, v) -> {
                    if (k == null || k.isBlank()) return;
                    if (k.startsWith("{")) {
                        x.comment(" Namespaced parameter " + k + " cannot be expressed in Ant and was skipped ");
                    } else {
                        x.leaf("param", "name", k, "expression", antEsc(v));
                    }
                });
                x.close();
            }
            x.leaf("delete", "dir", "${work.dir}", "quiet", "true");
            x.close();
            x.close();
        });
    }

    /** Stop Ant treating user text such as ${x} as a property reference. */
    private static String antEsc(String s) {
        return s == null ? "" : s.replace("$", "$$");
    }

    // ================================================================ path helpers

    private static Path baseDir(Path file) {
        return file.toAbsolutePath().normalize().getParent();
    }

    /** Relative path with forward slashes; absolute if no relative path exists (e.g. another drive). */
    private static String ref(Path base, Path target) {
        Path abs = target.toAbsolutePath().normalize();
        try {
            return base.relativize(abs).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return abs.toString().replace('\\', '/');
        }
    }

    /** Like ref() but percent-encoded, because XProc href values are URIs. */
    private static String uriRef(Path base, Path target) {
        Path abs = target.toAbsolutePath().normalize();
        try {
            String rel = base.relativize(abs).toString().replace('\\', '/');
            return new URI(null, null, rel, null).toASCIIString();
        } catch (IllegalArgumentException | URISyntaxException e) {
            return abs.toUri().toString();
        }
    }

    // ================================================================ tiny indenting XML writer

    private static void write(Path file, String prefix, String ns, Consumer<Xml> body) throws IOException {
        try (OutputStream os = Files.newOutputStream(file)) {
            Xml x = new Xml(os, prefix, ns);
            body.accept(x);
            x.finish();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static final class Xml {
        private final XMLStreamWriter w;
        private final String prefix, ns;
        private int depth;
        private boolean first = true;

        Xml(OutputStream os, String prefix, String ns) {
            this.prefix = prefix;
            this.ns = ns;
            this.w = create(os);
        }

        private static XMLStreamWriter create(OutputStream os) {
            try {
                XMLStreamWriter w = XMLOutputFactory.newInstance().createXMLStreamWriter(os, "UTF-8");
                w.writeStartDocument("UTF-8", "1.0");
                return w;
            } catch (XMLStreamException e) {
                throw new UncheckedIOException(new IOException(e));
            }
        }

        void open(String name, String... kv) {
            start(name, kv, false);
            depth++;
        }

        void leaf(String name, String... kv) {
            start(name, kv, true);
        }

        void comment(String text) {
            try {
                newline();
                w.writeComment(text);
            } catch (XMLStreamException e) {
                throw new UncheckedIOException(new IOException(e));
            }
        }

        void close() {
            depth--;
            try {
                newline();
                w.writeEndElement();
            } catch (XMLStreamException e) {
                throw new UncheckedIOException(new IOException(e));
            }
        }

        void finish() {
            try {
                w.writeEndDocument();
                w.flush();
                w.close();
            } catch (XMLStreamException e) {
                throw new UncheckedIOException(new IOException(e));
            }
        }

        private void newline() throws XMLStreamException {
            w.writeCharacters("\n" + "  ".repeat(depth));
        }

        private void start(String name, String[] kv, boolean empty) {
            try {
                boolean root = first;
                if (!first) newline();
                first = false;
                if (empty) w.writeEmptyElement(prefix, name, ns);
                else w.writeStartElement(prefix, name, ns);
                if (root && !ns.isEmpty()) {
                    if (prefix.isEmpty()) w.writeDefaultNamespace(ns);
                    else w.writeNamespace(prefix, ns);
                }
                for (int i = 0; i + 1 < kv.length; i += 2) {
                    w.writeAttribute(kv[i], kv[i + 1] == null ? "" : kv[i + 1]);
                }
            } catch (XMLStreamException e) {
                throw new UncheckedIOException(new IOException(e));
            }
        }
    }
}
