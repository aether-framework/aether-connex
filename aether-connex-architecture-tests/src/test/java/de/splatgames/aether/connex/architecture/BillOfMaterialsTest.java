package de.splatgames.aether.connex.architecture;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

// A project that imports aether-connex-bom receives everything the BOM's effective model manages,
// inherited entries included, and in Maven the first import wins. While the BOM had aether-connex as
// its parent, that was also every test and benchmark tool this repository manages for itself, and a
// project importing it before the JUnit BOM ended up on another major version of JUnit without a
// word. The BOM therefore has no parent, and these checks keep the copy of the coordinates and of
// the library versions it carries in step with the root pom.xml.
//
// The effective model is computed here from the XML, the way Maven assembles it for an import:
// the dependencyManagement of the pom and of every parent it names, with ${...} resolved from the
// properties along that chain. Profiles are left out because Maven does not activate the profiles of
// an imported pom from the importing project's command line.
class BillOfMaterialsTest {

    private static final String GROUP = "de.splatgames.aether.connex";
    private static final String BOM_MODULE = "aether-connex-bom";

    // The libraries the published modules need at run time, by group. Anything else in the BOM is
    // something a consumer did not ask Connex to decide.
    private static final Set<String> RUNTIME_LIBRARY_GROUPS = Set.of(
            "io.netty", "org.slf4j", "com.github.luben", "de.splatgames.aether.datafixers");

    // What the root pom.xml manages for this repository's own tests, benchmarks and compilation.
    private static final Set<String> TOOL_GROUPS = Set.of(
            "org.junit", "org.junit.jupiter", "org.junit.platform", "org.assertj", "com.tngtech.archunit",
            "com.code-intelligence", "org.openjdk.jmh", "org.hdrhistogram", "org.jetbrains");

    private static final Pattern PROPERTY_REFERENCE = Pattern.compile("\\$\\{([^}]+)}");

    @Test
    void theBomInheritsNothing() {
        assertThat(child(pom(bomPom()).getDocumentElement(), "parent"))
                .as("a parent's dependencyManagement is part of what an import passes on, so a "
                        + "parent pom puts the parent's test tools into every project that imports "
                        + "the BOM")
                .isNull();
    }

    @Test
    void theBomManagesNoTestOrBuildToolOfThisRepository() {
        final List<Managed> managed = effectiveManagement(bomPom());

        assertThat(managed)
                .as("must have read the dependencyManagement of the BOM")
                .hasSizeGreaterThanOrEqualTo(10);
        assertThat(managed)
                .as("JUnit, AssertJ, ArchUnit, Jazzer, JMH, HdrHistogram and the JetBrains annotations "
                        + "are how this repository tests and builds itself; a project that imports "
                        + "the BOM chooses its own")
                .noneMatch(entry -> TOOL_GROUPS.contains(entry.groupId()));
        assertThat(managed)
                .as("the BOM manages the modules of Connex and the libraries they need at run time, "
                        + "and nothing else")
                .allMatch(entry -> entry.groupId().equals(GROUP)
                        || RUNTIME_LIBRARY_GROUPS.contains(entry.groupId()));
    }

    @Test
    void theBomManagesEveryPublishedModuleAndNoOtherModule() {
        final Set<String> managedModules = new TreeSet<>();
        for (final Managed entry : effectiveManagement(bomPom())) {
            if (entry.groupId().equals(GROUP)) {
                managedModules.add(entry.artifactId());
            }
        }

        assertThat(managedModules)
                .as("every module that is published is versioned by the BOM, and a module that is "
                        + "not published (skipPublishing) is not, because a consumer cannot resolve it")
                .containsExactlyInAnyOrderElementsOf(publishedModules());
    }

    @Test
    void theBomHasTheCoordinatesOfTheRootPom() {
        final Element root = pom(rootPom()).getDocumentElement();
        final Element bom = pom(bomPom()).getDocumentElement();

        assertThat(text(bom, "groupId")).isEqualTo(text(root, "groupId"));
        assertThat(text(bom, "version"))
                .as("without a parent the BOM names its version itself, and a release that moved "
                        + "only the root pom would publish a BOM pointing at the previous release; "
                        + "versions:set changes both with -DprocessAllModules=true")
                .isEqualTo(text(root, "version"));
    }

    @Test
    void everyLibraryTheBomManagesHasTheVersionTheModulesAreBuiltWith() {
        final Map<String, String> rootVersions = new HashMap<>();
        for (final Managed entry : effectiveManagement(rootPom())) {
            rootVersions.put(entry.key(), entry.version());
        }

        final List<Managed> libraries = effectiveManagement(bomPom()).stream()
                .filter(entry -> RUNTIME_LIBRARY_GROUPS.contains(entry.groupId()))
                .toList();
        assertThat(libraries)
                .as("Netty, SLF4J, zstd-jni and Aether Datafixers stay managed: a consumer relies on "
                        + "the BOM for the versions Connex was tested with")
                .extracting(Managed::groupId)
                .containsExactlyInAnyOrderElementsOf(RUNTIME_LIBRARY_GROUPS);
        for (final Managed library : libraries) {
            assertThat(library.version())
                    .as(library.key() + " in the BOM against the root pom.xml, which builds the modules")
                    .isEqualTo(rootVersions.get(library.key()));
        }
    }

    @Test
    void theBomIsPublishedWithTheSettingsOfTheOtherArtifacts() {
        final Element rootPublishing = releasePlugin(rootPom(), "central-publishing-maven-plugin");
        final Element bomPublishing = releasePlugin(bomPom(), "central-publishing-maven-plugin");

        assertThat(bomPublishing)
                .as("without the release profile of the root the BOM needs its own, or it would be "
                        + "missing from the deployment the other artifacts go out in")
                .isNotNull();
        assertThat(rootPublishing).isNotNull();
        assertThat(text(bomPublishing, "version")).isNotNull();
        final Map<String, String> rootConfiguration = childTexts(child(rootPublishing, "configuration"));
        rootConfiguration.remove("skipPublishing");
        assertThat(childTexts(child(bomPublishing, "configuration")))
                .as("one deployment, one set of settings")
                .isEqualTo(rootConfiguration);
        assertThat(releasePlugin(bomPom(), "maven-gpg-plugin"))
                .as("Maven Central takes no file without its signature")
                .isNotNull();
    }

    @Test
    void theEffectiveManagementIncludesWhatAParentManages(final @TempDir Path repository) throws IOException {
        // The shape the BOM had in 0.1.0, which the checks above have to fail on.
        Files.writeString(repository.resolve("pom.xml"), """
                <project>
                  <groupId>g</groupId><artifactId>parent</artifactId><version>1</version>
                  <properties><junit.version>6.1.3</junit.version></properties>
                  <dependencyManagement><dependencies>
                    <dependency>
                      <groupId>org.junit</groupId><artifactId>junit-bom</artifactId>
                      <version>${junit.version}</version><type>pom</type><scope>import</scope>
                    </dependency>
                  </dependencies></dependencyManagement>
                </project>
                """, StandardCharsets.UTF_8);
        Files.createDirectories(repository.resolve("bom"));
        Files.writeString(repository.resolve("bom/pom.xml"), """
                <project>
                  <parent><groupId>g</groupId><artifactId>parent</artifactId><version>1</version></parent>
                  <artifactId>bom</artifactId>
                  <dependencyManagement><dependencies>
                    <dependency>
                      <groupId>g</groupId><artifactId>a</artifactId><version>${project.version}</version>
                    </dependency>
                  </dependencies></dependencyManagement>
                </project>
                """, StandardCharsets.UTF_8);

        assertThat(effectiveManagement(repository.resolve("bom/pom.xml")))
                .as("an import passes on what the parent manages, with its properties resolved")
                .containsExactlyInAnyOrder(
                        new Managed("g", "a", "1"), new Managed("org.junit", "junit-bom", "6.1.3"));
    }

    // ---------------------------------------------------------------------------------------------

    private static @NotNull Path rootPom() {
        return RepositoryRoot.path().resolve("pom.xml");
    }

    private static @NotNull Path bomPom() {
        return RepositoryRoot.path().resolve(BOM_MODULE).resolve("pom.xml");
    }

    private static @NotNull Set<String> publishedModules() {
        final Path root = RepositoryRoot.path();
        final Set<String> published = new TreeSet<>();
        for (final Element module : descendants(pom(rootPom()).getDocumentElement(), "module")) {
            final String name = module.getTextContent().trim();
            if (name.equals(BOM_MODULE)) {
                continue;
            }
            final Path modulePom = root.resolve(name).resolve("pom.xml");
            assertThat(modulePom).as("module pom").isRegularFile();
            final Element properties = child(pom(modulePom).getDocumentElement(), "properties");
            final Element skip = properties == null ? null : child(properties, "skipPublishing");
            if (skip == null || !skip.getTextContent().trim().equals("true")) {
                published.add(name);
            }
        }
        assertThat(published).as("must have found the published modules").hasSizeGreaterThanOrEqualTo(10);
        return published;
    }

    /**
     * The dependencyManagement an import of this pom passes on: its own and its parents', in that
     * order, with every {@code ${...}} resolved from the properties of the whole chain.
     */
    private static @NotNull List<Managed> effectiveManagement(final @NotNull Path pomPath) {
        final List<Element> chain = new ArrayList<>();
        final Map<String, String> properties = new HashMap<>();
        Path current = pomPath;
        String version = null;
        while (current != null) {
            final Element project = pom(current).getDocumentElement();
            chain.add(project);
            final Element parent = child(project, "parent");
            if (version == null) {
                version = text(project, "version") != null ? text(project, "version")
                        : parent == null ? null : text(parent, "version");
            }
            final Element ownProperties = child(project, "properties");
            if (ownProperties != null) {
                // The child's value wins, so a parent's property is only taken where none is set yet.
                childTexts(ownProperties).forEach(properties::putIfAbsent);
            }
            if (parent == null) {
                current = null;
            } else {
                final String relative = text(parent, "relativePath") == null ? "../pom.xml"
                        : text(parent, "relativePath");
                final Path candidate = current.getParent().resolve(relative).normalize();
                current = Files.isRegularFile(candidate) ? candidate
                        : Files.isRegularFile(candidate.resolve("pom.xml")) ? candidate.resolve("pom.xml") : null;
            }
        }
        if (version != null) {
            properties.put("project.version", version);
        }

        final Map<String, Managed> managed = new LinkedHashMap<>();
        for (final Element project : chain) {
            final Element management = child(project, "dependencyManagement");
            final Element dependencies = management == null ? null : child(management, "dependencies");
            if (dependencies == null) {
                continue;
            }
            for (final Element dependency : children(dependencies, "dependency")) {
                final Managed entry = new Managed(
                        resolve(text(dependency, "groupId"), properties),
                        resolve(text(dependency, "artifactId"), properties),
                        resolve(text(dependency, "version"), properties));
                managed.putIfAbsent(entry.key(), entry);
            }
        }
        return List.copyOf(managed.values());
    }

    private static @Nullable Element releasePlugin(final @NotNull Path pomPath, final @NotNull String artifactId) {
        final Element project = pom(pomPath).getDocumentElement();
        final Element profiles = child(project, "profiles");
        if (profiles == null) {
            return null;
        }
        for (final Element profile : children(profiles, "profile")) {
            if (!"release".equals(text(profile, "id"))) {
                continue;
            }
            for (final Element plugin : descendants(profile, "plugin")) {
                if (artifactId.equals(text(plugin, "artifactId"))) {
                    return plugin;
                }
            }
        }
        return null;
    }

    private static @NotNull String resolve(final @Nullable String value,
                                           final @NotNull Map<String, String> properties) {
        if (value == null) {
            return "";
        }
        final Matcher reference = PROPERTY_REFERENCE.matcher(value);
        final StringBuilder out = new StringBuilder();
        while (reference.find()) {
            final String replacement = properties.get(reference.group(1));
            reference.appendReplacement(out, Matcher.quoteReplacement(
                    replacement == null ? reference.group() : replacement));
        }
        reference.appendTail(out);
        return out.toString();
    }

    private static @NotNull Document pom(final @NotNull Path path) {
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder().parse(path.toFile());
        } catch (final ParserConfigurationException | SAXException | IOException e) {
            throw new IllegalStateException("Failed to parse " + path, e);
        }
    }

    private static @NotNull List<Element> children(final @NotNull Element parent, final @NotNull String name) {
        final List<Element> found = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && element.getTagName().equals(name)) {
                found.add(element);
            }
        }
        return found;
    }

    private static @NotNull List<Element> descendants(final @NotNull Element parent, final @NotNull String name) {
        final List<Element> found = new ArrayList<>();
        final var nodes = parent.getElementsByTagName(name);
        for (int index = 0; index < nodes.getLength(); index++) {
            found.add((Element) nodes.item(index));
        }
        return found;
    }

    private static @Nullable Element child(final @NotNull Element parent, final @NotNull String name) {
        final List<Element> found = children(parent, name);
        return found.isEmpty() ? null : found.getFirst();
    }

    private static @Nullable String text(final @NotNull Element parent, final @NotNull String name) {
        final Element element = child(parent, name);
        return element == null ? null : element.getTextContent().trim();
    }

    private static @NotNull Map<String, String> childTexts(final @Nullable Element parent) {
        final Map<String, String> texts = new LinkedHashMap<>();
        if (parent == null) {
            return texts;
        }
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                texts.put(element.getTagName(), element.getTextContent().trim());
            }
        }
        return texts;
    }

    private record Managed(@NotNull String groupId, @NotNull String artifactId, @NotNull String version) {

        @NotNull String key() {
            return this.groupId + ":" + this.artifactId;
        }
    }
}
