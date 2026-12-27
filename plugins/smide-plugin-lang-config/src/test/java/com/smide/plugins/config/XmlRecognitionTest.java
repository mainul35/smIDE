package com.smide.plugins.config;

import com.smide.api.lang.Token;
import com.smide.api.lang.TokenType;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * XML is XML whatever the file is called.
 *
 * <p>The IDE files of other tools - IntelliJ's {@code .iml}, Eclipse's {@code .project}
 * and {@code .classpath} - are XML from their first byte to their last, and were being
 * shown as plain text because nothing claimed them by name.
 */
class XmlRecognitionTest {

    private static final ConfigLanguages.Xml XML = new ConfigLanguages.Xml(null);

    /** The first lines of a real IntelliJ module file, in the shape the repository has. */
    private static final String IML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <module external.linked.project.id="smIDE" type="java-module">
              <component name="NewModuleRootManager" inherit-compiler-output="true">
                <orderEntry type="inheritedJdk" />
              </component>
            </module>
            """;

    @Test
    void theIdeFilesOfOtherToolsAreXmlByName() {
        assertTrue(XML.matches(Path.of("smIDE.iml")));
        assertTrue(XML.matches(Path.of(".project")));
        assertTrue(XML.matches(Path.of(".classpath")));
    }

    @Test
    void aFileWithNoRecognisedExtensionIsXmlByItsContent() {
        assertTrue(XML.matchesContent(IML.getBytes(StandardCharsets.UTF_8)));
        assertTrue(XML.matchesContent("<!-- just a comment -->".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void aFileThatIsNotXmlIsNotClaimedByContent() {
        assertFalse(XML.matchesContent("key = value\n".getBytes(StandardCharsets.UTF_8)));
        assertFalse(XML.matchesContent(new byte[0]));
    }

    @Test
    void aBomBeforeTheDeclarationDoesNotHideTheXml() {
        byte[] withBom = ("\uFEFF" + IML).getBytes(StandardCharsets.UTF_8);

        assertTrue(XML.matchesContent(withBom));
    }

    @Test
    void anImlFileIsHighlightedAsXml() {
        Set<TokenType> types = new HashSet<>();
        for (Token token : XML.highlighter().tokenize(IML)) {
            types.add(token.type());
        }

        assertTrue(types.contains(TokenType.PREPROCESSOR), "the XML declaration");
        assertTrue(types.contains(TokenType.TAG), "the tags");
        assertTrue(types.contains(TokenType.ATTRIBUTE), "the attribute names");
        assertTrue(types.contains(TokenType.STRING), "the quoted values");
    }
}