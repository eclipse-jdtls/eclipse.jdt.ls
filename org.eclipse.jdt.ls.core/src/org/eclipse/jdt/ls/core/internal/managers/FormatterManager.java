/*******************************************************************************
 * Copyright (c) 2000, 2011 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Based on org.eclipse.jdt.internal.ui.preferences.formatter.ProfileStore
 * Contributors:
 *     IBM Corporation - initial API and implementation
 *******************************************************************************/
package org.eclipse.jdt.ls.core.internal.managers;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.jdt.core.formatter.DefaultCodeFormatterConstants;
import org.eclipse.jdt.internal.ui.preferences.formatter.ProfileVersionerCore;
import org.eclipse.jdt.ls.core.internal.IConstants;
import org.eclipse.jdt.ls.core.internal.JavaLanguageServerPlugin;
import org.eclipse.jdt.ls.core.internal.handlers.FormatterHandler;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;


/**
 * load/store profiles from/to profilesKey
 */
public class FormatterManager {

	/** The default encoding to use */
	public static final String ENCODING= "UTF-8"; //$NON-NLS-1$

	protected static final String VERSION_KEY_SUFFIX= ".version"; //$NON-NLS-1$

	public static final String CODE_FORMATTER_PROFILE_KIND = "CodeFormatterProfile"; //$NON-NLS-1$

	/**
	 * A SAX event handler to parse the xml format for profiles.
	 */
	private final static class ProfileDefaultHandler extends DefaultHandler {

		private String profileName;
		protected String fName;
		private Map<String, String> fSettings;
		private String fKind;
		private int fVersion;
		private boolean reading = false;

		/**
		 * @param profileName
		 */
		private ProfileDefaultHandler(String profileName) {
			this.profileName = profileName;
			if (this.profileName != null && this.profileName.isBlank()) {
				this.profileName = null;
			}
		}

		@Override
		public void startElement(String uri, String localName, String qName, Attributes attributes) throws SAXException {
			if (qName.equals(XML_NODE_SETTING)) {
				if (reading) {
					final String key = attributes.getValue(XML_ATTRIBUTE_ID);
					final String value = attributes.getValue(XML_ATTRIBUTE_VALUE);
					fSettings.put(key, value);
				}
			} else if (qName.equals(XML_NODE_PROFILE)) {
				fName= attributes.getValue(XML_ATTRIBUTE_NAME);
				if (profileName == null || profileName.equals(fName)) {
					reading = true;
					fKind = attributes.getValue(XML_ATTRIBUTE_PROFILE_KIND);
					if (fKind == null) {
						fKind = CODE_FORMATTER_PROFILE_KIND;
					}
					fSettings = new HashMap<>(200);
					try {
						fVersion = Integer.parseInt(attributes.getValue(XML_ATTRIBUTE_VERSION));
					} catch (NumberFormatException e) {
						fVersion = ProfileVersionerCore.getCurrentVersion();
					}
				}
			}
			else if (qName.equals(XML_NODE_ROOT)) {
				// ignore
			}
		}

		@Override
		public void endElement(String uri, String localName, String qName) {
			if (qName.equals(XML_NODE_PROFILE)) {
				if (reading) {
					reading = false;
				}
			}
		}

		private Map<String, String> getSettings() {
			return fSettings;
		}

		public int getVersion() {
			return fVersion;
		}

	}

	/**
	 * Identifiers for the XML file.
	 */
	private final static String XML_NODE_ROOT= "profiles"; //$NON-NLS-1$
	private final static String XML_NODE_PROFILE= "profile"; //$NON-NLS-1$
	private final static String XML_NODE_SETTING= "setting"; //$NON-NLS-1$

	private final static String XML_ATTRIBUTE_ID= "id"; //$NON-NLS-1$
	private final static String XML_ATTRIBUTE_NAME= "name"; //$NON-NLS-1$
	private final static String XML_ATTRIBUTE_PROFILE_KIND= "kind"; //$NON-NLS-1$
	private final static String XML_ATTRIBUTE_VALUE= "value"; //$NON-NLS-1$
	private final static String XML_ATTRIBUTE_VERSION= "version"; //$NON-NLS-1$

	public static final String DEFAULT_GENERATED_PROFILE_NAME = "GeneratedProfile";

	/**
	 * The formatter options most commonly asked about/customized (gathered from formatter-related
	 * issues in vscode-java and eclipse.jdt.ls), in the order they should appear in a generated
	 * settings template - see {@link #generateSettingsTemplate(Map, String)}. Every other available
	 * option still appears in the generated template, just further down and commented out, since
	 * there's no settings UI a user could otherwise discover them through.
	 */
	private static final LinkedHashMap<String, String> PROMOTED_SETTINGS = new LinkedHashMap<>();
	static {
		// Looked up once from the real defaults - including jdt.ls's own overrides, e.g.
		// FORMATTER_JOIN_WRAPPED_LINES, where JDT core's raw default is true but jdt.ls's effective
		// default is false - rather than hand-copied, so a description can never drift out of sync
		// with the actual default it's describing.
		Map<String, String> defaults = FormatterHandler.getCombinedDefaultFormatterSettings();
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_LINE_SPLIT, withDefault("Specify the length of the page. Beyond this length, the formatter will try to split the code.", DefaultCodeFormatterConstants.FORMATTER_LINE_SPLIT, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_LINE_LENGTH, withDefault("Specify the line length for comments.", DefaultCodeFormatterConstants.FORMATTER_COMMENT_LINE_LENGTH, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_JOIN_WRAPPED_LINES, withDefault("Specify whether the formatter can join wrapped lines or not.", DefaultCodeFormatterConstants.FORMATTER_JOIN_WRAPPED_LINES, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_USE_ON_OFF_TAGS, withDefault("Use the disabling and enabling tags defined respectively by the disabling_tag and the enabling_tag options.", DefaultCodeFormatterConstants.FORMATTER_USE_ON_OFF_TAGS, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_DISABLING_TAG, withDefault("Define the tag to put in a comment to disable the formatting.", DefaultCodeFormatterConstants.FORMATTER_DISABLING_TAG, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_ENABLING_TAG, withDefault("Define the tag to put in a comment to enable the formatting.", DefaultCodeFormatterConstants.FORMATTER_ENABLING_TAG, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_INDENT_PARAMETER_DESCRIPTION, withDefault("Control whether description of Javadoc parameters are indented.", DefaultCodeFormatterConstants.FORMATTER_COMMENT_INDENT_PARAMETER_DESCRIPTION, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_INDENT_ROOT_TAGS, withDefault("Control whether Javadoc root tags are indented.", DefaultCodeFormatterConstants.FORMATTER_COMMENT_INDENT_ROOT_TAGS, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_ALIGN_TAGS_DESCREIPTIONS_GROUPED, withDefault("Control whether descriptions and names in Javadoc root tags should be aligned and grouped by tag type.", DefaultCodeFormatterConstants.FORMATTER_COMMENT_ALIGN_TAGS_DESCREIPTIONS_GROUPED, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_ALIGN_TAGS_NAMES_DESCRIPTIONS, withDefault("Control whether names and descriptions in Javadoc root tags should be aligned.", DefaultCodeFormatterConstants.FORMATTER_COMMENT_ALIGN_TAGS_NAMES_DESCRIPTIONS, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_CLEAR_BLANK_LINES_IN_JAVADOC_COMMENT, withDefault("Control whether blank lines are cleared inside Javadoc comments.", DefaultCodeFormatterConstants.FORMATTER_COMMENT_CLEAR_BLANK_LINES_IN_JAVADOC_COMMENT, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_BLANK_LINES_BETWEEN_IMPORT_GROUPS, withDefault("Control blank lines between import groups.", DefaultCodeFormatterConstants.FORMATTER_BLANK_LINES_BETWEEN_IMPORT_GROUPS, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_LINE_COMMENT, withDefault("Control whether single line comments are formatted.", DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_LINE_COMMENT, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_BLOCK_COMMENT, withDefault("Control whether multiple line comments are formatted.", DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_BLOCK_COMMENT, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_JAVADOC_COMMENT, withDefault("Control whether Javadoc comments are formatted.", DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_JAVADOC_COMMENT, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_PARENTHESES_POSITIONS_IN_METHOD_INVOCATION, withDefault("Position parentheses in method invocations.", DefaultCodeFormatterConstants.FORMATTER_PARENTHESES_POSITIONS_IN_METHOD_INVOCATION, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_KEEP_LOOP_BODY_BLOCK_ON_ONE_LINE, withDefault("Control whether a loop body block should be kept on one line.", DefaultCodeFormatterConstants.FORMATTER_KEEP_LOOP_BODY_BLOCK_ON_ONE_LINE, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_KEEP_ANONYMOUS_TYPE_DECLARATION_ON_ONE_LINE, withDefault("Control whether an anonymous type declaration should be kept on one line.", DefaultCodeFormatterConstants.FORMATTER_KEEP_ANONYMOUS_TYPE_DECLARATION_ON_ONE_LINE, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_KEEP_TYPE_DECLARATION_ON_ONE_LINE, withDefault("Control whether a type declaration should be kept on one line.", DefaultCodeFormatterConstants.FORMATTER_KEEP_TYPE_DECLARATION_ON_ONE_LINE, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_KEEP_METHOD_BODY_ON_ONE_LINE, withDefault("Control whether a method body should be kept on one line.", DefaultCodeFormatterConstants.FORMATTER_KEEP_METHOD_BODY_ON_ONE_LINE, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_INSERT_SPACE_AFTER_CLOSING_ANGLE_BRACKET_IN_TYPE_ARGUMENTS, withDefault("Insert a space after the closing angle bracket in type arguments.", DefaultCodeFormatterConstants.FORMATTER_INSERT_SPACE_AFTER_CLOSING_ANGLE_BRACKET_IN_TYPE_ARGUMENTS, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_INSERT_SPACE_AFTER_OPENING_BRACE_IN_ARRAY_INITIALIZER, withDefault("Insert a space after the opening brace in an array initializer.", DefaultCodeFormatterConstants.FORMATTER_INSERT_SPACE_AFTER_OPENING_BRACE_IN_ARRAY_INITIALIZER, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_INSERT_SPACE_BEFORE_CLOSING_BRACE_IN_ARRAY_INITIALIZER, withDefault("Insert a space before the closing brace in an array initializer.", DefaultCodeFormatterConstants.FORMATTER_INSERT_SPACE_BEFORE_CLOSING_BRACE_IN_ARRAY_INITIALIZER, defaults));
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_BRACE_POSITION_FOR_BLOCK, withDefault("Specify the position of a block's opening brace.", DefaultCodeFormatterConstants.FORMATTER_BRACE_POSITION_FOR_BLOCK, defaults));
		// Deliberately not run through withDefault(): the real default for these is an opaque packed
		// alignment bitmask integer, not meaningful to quote in a one-line description.
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_ALIGNMENT_FOR_ENUM_CONSTANTS, "Specify the wrapping/alignment style for enum constants.");
		PROMOTED_SETTINGS.put(DefaultCodeFormatterConstants.FORMATTER_ALIGNMENT_FOR_PARAMETERS_IN_METHOD_DECLARATION, "Specify the wrapping/alignment style for parameters in a method declaration.");
	}

	/**
	 * Appends the real current default value of {@code id} (looked up from {@code defaults}) to
	 * {@code baseDescription}, e.g. {@code "Defaults to '120'."} - quoted the same way the value
	 * would appear in the generated {@code <setting value="...">} itself, since some default values
	 * (e.g. {@code do not insert}) aren't natural English on their own.
	 */
	private static String withDefault(String baseDescription, String id, Map<String, String> defaults) {
		String value = defaults.get(id);
		return value == null ? baseDescription : baseDescription + " Defaults to '" + value + "'.";
	}

	public FormatterManager() {
	}

	/**
	 * Read the available profiles from the internal XML file and return them as
	 * collection or <code>null</code> if the file is not a profile file.
	 *
	 * @param file
	 *            The file to read from
	 * @return returns a map of formatter options or <code>null</code>
	 * @throws CoreException
	 */
	public Map<String, String> readSettingsFromFile(File file, String profileName) throws CoreException {
		try (FileInputStream reader = new FileInputStream(file)) {
			return readSettingsFromStream(new InputSource(reader), profileName);
		} catch (IOException e) {
			throw new CoreException(new Status(IStatus.WARNING, IConstants.PLUGIN_ID, e.getMessage(), e));
		}
	}

	/**
	 * Load profiles from a XML stream and add them to a map or <code>null</code> if the source is not a profile store.
	 * @param inputSource The input stream
	 * @return returns a list of <code>CustomProfile</code> or <code>null</code>
	 * @throws CoreException
	 */
	public static Map<String, String> readSettingsFromStream(InputSource inputSource, String profileName) throws CoreException {
		final ProfileDefaultHandler handler = new ProfileDefaultHandler(profileName);
		try {
			final SAXParserFactory factory = SAXParserFactory.newInstance();
			final SAXParser parser = factory.newSAXParser();
			parser.parse(inputSource, handler);
		} catch (Exception e) {
			throw new CoreException(new Status(IStatus.WARNING, IConstants.PLUGIN_ID, e.getMessage(), e));
		}
		int version = handler.getVersion();
		if (handler.getSettings() == null) {
			if (!Objects.equals(profileName, handler.fName)) {
				JavaLanguageServerPlugin.logError("Invalid settings: java.format.settings.profile=" + profileName + ". The '" + profileName + "' profile doesn't exist.");
			} else {
				JavaLanguageServerPlugin.logError("Invalid Formatter settings. Check 'java.format.settings.url' and 'java.format.settings.profile'");
			}
			return Collections.emptyMap();
		}
		if (version == ProfileVersionerCore.getCurrentVersion()) {
			return handler.getSettings();
		}
		return ProfileVersionerCore.updateAndComplete(handler.getSettings(), version);
	}

	/**
	 * Generates a starter {@code java.format.settings.url} XML file from the given settings
	 * (typically {@link org.eclipse.jdt.ls.core.internal.handlers.FormatterHandler#getCombinedDefaultFormatterSettings()}),
	 * readable as-is by {@link #readSettingsFromStream}. There's no settings UI a user could
	 * otherwise discover the ~300 available formatter options through - short of already knowing to
	 * export a profile from desktop Eclipse's own Formatter preferences page - so every option
	 * appears in the generated file: the options most commonly asked about/customized
	 * ({@link #PROMOTED_SETTINGS}) are live and documented with a one-line comment at the top: every
	 * other option appears further down, commented out, with its current value, so a user has
	 * something to search/uncomment instead of a blank reference.
	 *
	 * @param currentSettings the current effective formatter settings to seed the template with
	 * @param profileName the profile name to give the generated profile
	 * @return the generated XML content, in the same format {@link #readSettingsFromStream} parses
	 */
	public static String generateSettingsTemplate(Map<String, String> currentSettings, String profileName) {
		String name = (profileName == null || profileName.isBlank()) ? DEFAULT_GENERATED_PROFILE_NAME : profileName;
		int version = ProfileVersionerCore.getCurrentVersion();
		StringBuilder sb = new StringBuilder();
		sb.append("<?xml version=\"1.0\" encoding=\"").append(ENCODING).append("\"?>\n\n");
		sb.append('<').append(XML_NODE_ROOT).append(' ').append(XML_ATTRIBUTE_VERSION).append("=\"").append(version).append("\">\n");
		sb.append('<').append(XML_NODE_PROFILE)
				.append(' ').append(XML_ATTRIBUTE_PROFILE_KIND).append("=\"").append(CODE_FORMATTER_PROFILE_KIND).append('"')
				.append(' ').append(XML_ATTRIBUTE_NAME).append("=\"").append(escapeXmlAttribute(name)).append('"')
				.append(' ').append(XML_ATTRIBUTE_VERSION).append("=\"").append(version).append("\">\n\n");

		sb.append("\t<!-- The settings below are the ones most commonly customized. Every other available setting appears\n");
		sb.append("\t     further down, commented out with its current value - uncomment and edit any of them to override. -->\n\n");
		for (Map.Entry<String, String> promoted : PROMOTED_SETTINGS.entrySet()) {
			String id = promoted.getKey();
			String value = currentSettings.getOrDefault(id, "");
			sb.append("\t<!-- ").append(escapeXmlComment(promoted.getValue())).append(" -->\n");
			sb.append('\t').append(settingElement(id, value)).append("\n\n");
		}

		// Sorted for scanability - there's no other grouping a user without Eclipse-internals
		// knowledge could use to find a specific option in a list this long.
		Map<String, String> remaining = new TreeMap<>(currentSettings);
		PROMOTED_SETTINGS.keySet().forEach(remaining::remove);
		for (Map.Entry<String, String> entry : remaining.entrySet()) {
			sb.append("\t<!-- ").append(commentedSettingElement(entry.getKey(), entry.getValue())).append(" -->\n");
		}

		sb.append('\n').append("</").append(XML_NODE_PROFILE).append(">\n");
		sb.append("</").append(XML_NODE_ROOT).append(">\n");
		return sb.toString();
	}

	private static String settingElement(String id, String value) {
		return '<' + XML_NODE_SETTING + ' ' + XML_ATTRIBUTE_ID + "=\"" + escapeXmlAttribute(id) + '"'
				+ ' ' + XML_ATTRIBUTE_VALUE + "=\"" + escapeXmlAttribute(value) + "\"/>";
	}

	/**
	 * Like {@link #settingElement}, but for a {@code <setting>} that's about to be wrapped in an XML
	 * comment (the long tail of non-promoted options) rather than left live. Plain {@link
	 * #escapeXmlAttribute} isn't enough there: it never touches hyphens, but a value containing "--"
	 * (e.g. a custom {@code disabling_tag}/{@code enabling_tag} - these come from the project's
	 * actual current settings, not something this class controls) would land inside an XML comment
	 * verbatim, and XML comments must never contain "--" anywhere in their text - producing a
	 * template {@link #readSettingsFromStream} itself can't parse. Hyphens are encoded as character
	 * references rather than stripped/altered so the value still decodes back correctly as a normal
	 * attribute if a user removes the comment markers around this line.
	 */
	private static String commentedSettingElement(String id, String value) {
		return '<' + XML_NODE_SETTING + ' ' + XML_ATTRIBUTE_ID + "=\"" + escapeXmlAttributeForComment(id) + '"'
				+ ' ' + XML_ATTRIBUTE_VALUE + "=\"" + escapeXmlAttributeForComment(value) + "\"/>";
	}

	private static String escapeXmlAttribute(String value) {
		if (value == null) {
			return "";
		}
		return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

	private static String escapeXmlAttributeForComment(String value) {
		// Order matters: escape normally first, then neutralize hyphens - a character reference's own
		// "&" must not be re-escaped by a second pass of escapeXmlAttribute.
		return escapeXmlAttribute(value).replace("-", "&#45;");
	}

	/**
	 * XML comments can't contain "--" anywhere in their text - defensive, since the descriptions
	 * above are hand-written and currently don't contain it, but this keeps a future edit from
	 * silently producing invalid XML.
	 */
	private static String escapeXmlComment(String text) {
		if (text == null) {
			return "";
		}
		return text.replace("--", "——");
	}

}
