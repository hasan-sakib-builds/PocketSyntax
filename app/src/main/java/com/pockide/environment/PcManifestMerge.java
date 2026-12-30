package com.pockide.environment;

import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Adds what library manifests declare (permissions, components, providers, meta-data) to the app manifest.
 * The app's own declarations always win. tools:node="remove"/"removeAll" on app elements is honoured.
 * Not a full AGP merger: tools:replace, placeholders other than applicationId and conflicts are not handled.
 */
final class PcManifestMerge implements PcStep {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String TOOLS = "http://schemas.android.com/tools";

    @Override public String name() { return "Merge manifests"; }

    @Override
    public void run(PcCtx c) throws PcException {
        PcProject p = c.project;
        try {
            Document app = parse(p.manifest);
            for (PcLib lib : p.libraries) {
                File f = new File(lib.dir, "AndroidManifest.xml");
                if (!f.isFile()) continue;
                Document d = parse(f);
                String pkg = d.getDocumentElement().getAttribute("package");
                merge(app, app.getDocumentElement(), d.getDocumentElement(), pkg, p.appId());
            }
            strip(app.getDocumentElement());
            p.workDir.mkdirs();
            File out = new File(p.workDir, "AndroidManifest.merged.xml");
            TransformerFactory.newInstance().newTransformer().transform(new DOMSource(app), new StreamResult(out));
            p.manifest = out;
        } catch (Exception e) {
            throw new PcException("Manifest merge failed: " + e.getMessage(), e);
        }
    }

    private static Document parse(File f) throws Exception {
        DocumentBuilderFactory b = DocumentBuilderFactory.newInstance();
        b.setNamespaceAware(true);
        return b.newDocumentBuilder().parse(f);
    }

    private static void merge(Document app, Element into, Element from, String libPkg, String appId) {
        for (Node n = from.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element)) continue;
            Element e = (Element) n;
            String tag = e.getTagName();
            if (tag.equals("uses-sdk") || tag.startsWith("instrumentation")) continue;
            Element copy = (Element) app.importNode(e, true);
            fix(copy, libPkg, appId);
            Element same = find(into, copy);
            if (same == null) {
                if (!removedAll(into, tag)) into.appendChild(copy);
            } else if (!"remove".equals(same.getAttributeNS(TOOLS, "node"))
                    && (tag.equals("application") || tag.equals("queries") || tag.equals("provider")
                        || tag.equals("activity") || tag.equals("service") || tag.equals("receiver"))) {
                merge(app, same, copy, libPkg, appId);      // e.g. several meta-data inside androidx.startup
            }
        }
    }

    /** Fills ${applicationId} and makes relative class names absolute against the library's package. */
    private static void fix(Element e, String libPkg, String appId) {
        for (int i = 0; i < e.getAttributes().getLength(); i++) {
            Node a = e.getAttributes().item(i);
            a.setNodeValue(a.getNodeValue().replace("${applicationId}", appId));
        }
        String t = e.getTagName();
        String name = e.getAttributeNS(ANDROID, "name");
        if (name.startsWith(".") && (t.equals("activity") || t.equals("service") || t.equals("receiver")
                || t.equals("provider") || t.equals("application"))) {
            e.setAttributeNS(ANDROID, "android:name", libPkg + name);
        }
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling())
            if (n instanceof Element) fix((Element) n, libPkg, appId);
    }

    /** Same tag and same android:name. Elements without a name match by tag only if they are containers. */
    private static Element find(Element parent, Element like) {
        String name = like.getAttributeNS(ANDROID, "name");
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element) || !((Element) n).getTagName().equals(like.getTagName())) continue;
            if (name.length() == 0) {
                if (like.getTagName().equals("application") || like.getTagName().equals("queries")) return (Element) n;
                if (n.isEqualNode(like)) return (Element) n;
            } else if (name.equals(((Element) n).getAttributeNS(ANDROID, "name"))) {
                return (Element) n;
            }
        }
        return null;
    }

    private static boolean removedAll(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling())
            if (n instanceof Element && ((Element) n).getTagName().equals(tag)
                    && "removeAll".equals(((Element) n).getAttributeNS(TOOLS, "node"))) return true;
        return false;
    }

    private static void strip(Element e) {
        Node n = e.getFirstChild();
        while (n != null) {
            Node next = n.getNextSibling();
            if (n instanceof Element) {
                String mode = ((Element) n).getAttributeNS(TOOLS, "node");
                if (mode.startsWith("remove")) e.removeChild(n);
                else strip((Element) n);
            }
            n = next;
        }
    }
}
