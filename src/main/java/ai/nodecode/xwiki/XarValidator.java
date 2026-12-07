package ai.nodecode.xwiki;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Validates an XWiki XAR archive for manifest integrity, XML well-formedness,
 * and required Nodecode extension objects.
 */
public final class XarValidator {

    private XarValidator() {
    }

    public record ValidationReport(
            String extensionId,
            String version,
            List<String> documentReferences,
            Set<String> classNames
    ) {
    }

    public static ValidationReport validate(Path xarPath) throws IOException {
        DocumentBuilder builder = createSecureBuilder();
        Set<String> zipNames = new LinkedHashSet<>();
        List<String> manifestRefs = new ArrayList<>();
        Set<String> discoveredClasses = new LinkedHashSet<>();
        String extensionId;
        String version;

        try (ZipFile zip = new ZipFile(xarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (!e.isDirectory()) {
                    zipNames.add(e.getName());
                }
            }
            ZipEntry pkgEntry = zip.getEntry("package.xml");
            if (pkgEntry == null) {
                throw new IOException("XAR is missing package.xml");
            }
            Document pkgDoc = parseEntry(builder, zip, pkgEntry);
            extensionId = textOfFirst(pkgDoc, "extensionId");
            version = textOfFirst(pkgDoc, "version");
            if (extensionId.isEmpty() || version.isEmpty()) {
                throw new IOException("package.xml missing extensionId or version");
            }
            NodeList files = pkgDoc.getElementsByTagName("file");
            for (int i = 0; i < files.getLength(); i++) {
                String ref = files.item(i).getTextContent().trim();
                if (ref.isEmpty()) {
                    throw new IOException("Empty <file> entry in package.xml");
                }
                manifestRefs.add(ref);
                String expectedPath = ref.replace('.', '/') + ".xml";
                ZipEntry docEntry = zip.getEntry(expectedPath);
                if (docEntry == null) {
                    throw new IOException("Manifest entry " + ref + " missing archive file " + expectedPath);
                }
                Document xdoc = parseEntry(builder, zip, docEntry);
                Element root = xdoc.getDocumentElement();
                if (!"xwikidoc".equals(root.getTagName())) {
                    throw new IOException(expectedPath + " root element must be <xwikidoc>");
                }
                String docRef = root.getAttribute("reference");
                if (!ref.equals(docRef)) {
                    throw new IOException(expectedPath + " reference '" + docRef + "' does not match manifest '" + ref + "'");
                }
                NodeList classNodes = xdoc.getElementsByTagName("className");
                for (int j = 0; j < classNodes.getLength(); j++) {
                    String cn = classNodes.item(j).getTextContent().trim();
                    if (!cn.isEmpty()) {
                        discoveredClasses.add(cn);
                    }
                }
                NodeList clsTags = xdoc.getElementsByTagName("class");
                for (int j = 0; j < clsTags.getLength(); j++) {
                    if (clsTags.item(j) instanceof Element ce) {
                        NodeList names = ce.getElementsByTagName("name");
                        if (names.getLength() > 0) {
                            String cn = names.item(0).getTextContent().trim();
                            if (!cn.isEmpty()) {
                                discoveredClasses.add(cn);
                            }
                        }
                    }
                }
            }
            for (String z : zipNames) {
                if (!"package.xml".equals(z)) {
                    String ref = z.endsWith(".xml") ? z.substring(0, z.length() - 4).replace('/', '.') : z;
                    if (!manifestRefs.contains(ref)) {
                        throw new IOException("Unlisted archive file in XAR: " + z);
                    }
                }
            }
        }

        return new ValidationReport(extensionId, version, manifestRefs, discoveredClasses);
    }

    private static DocumentBuilder createSecureBuilder() throws IOException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setExpandEntityReferences(false);
            return f.newDocumentBuilder();
        } catch (Exception e) {
            throw new IOException("Failed to initialize secure XML parser", e);
        }
    }

    private static Document parseEntry(DocumentBuilder builder, ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return builder.parse(in);
        } catch (Exception e) {
            throw new IOException("Malformed XML in " + entry.getName() + ": " + e.getMessage(), e);
        }
    }

    private static String textOfFirst(Document doc, String tag) {
        NodeList nl = doc.getElementsByTagName(tag);
        if (nl.getLength() == 0) {
            return "";
        }
        return nl.item(0).getTextContent().trim();
    }
}
