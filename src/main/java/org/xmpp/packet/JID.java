/**
 * Copyright (C) 2004-2026 Jive Software. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.xmpp.packet;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import gnu.inet.encoding.IDNA;
import gnu.inet.encoding.Stringprep;
import net.jcip.annotations.Immutable;
import org.xmpp.util.JIDWeigher;
import org.xmpp.util.ValueWrapper;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * An XMPP address (JID). A JID is made up of a node (generally a username), a
 * domain, and a resource. The node and resource are optional; domain is
 * required. In simple ABNF form:
 *
 * <ul>
 * <li>jid = [ node "@" ] domain [ "/" resource ]</li>
 * </ul>
 *
 * Some sample JID's:
 * <ul>
 * <li><code>user@example.com</code></li>
 * <li><code>user@example.com/home</code></li>
 * <li><code>example.com</code></li>
 * </ul>
 *
 * Each allowable portion of a JID (node, domain, and resource) must not be more
 * than 1023 bytes in length, resulting in a maximum total size (including the
 * '@' and '/' separators) of 3071 bytes.
 *
 * JID instances are immutable. Multiple threads can act on data represented by
 * JID objects without concern of the data being changed by other threads.
 *
 * @author Matt Tucker
 * @author Guus der Kinderen, guus.der.kinderen@gmail.com
 */
@Immutable
public class JID implements Comparable<JID>, Serializable {

    private static final long serialVersionUID = 8135170608402192877L;

    // Stringprep operations are very expensive. Therefore, we cache node, domain and
    // resource values that have already had stringprep applied so that we can check
    // incoming values against the cache.
    public static final Cache<String, ValueWrapper<String>> NODEPREP_CACHE =
            Caffeine.newBuilder()
            .weigher( new JIDWeigher() )
            .maximumWeight( 1000000 )
            .expireAfterWrite( Duration.ofMinutes( 30 ) )
            .recordStats()
            .build();

    public static final Cache<String, ValueWrapper<String>> DOMAINPREP_CACHE =
            Caffeine.newBuilder()
            .weigher( new JIDWeigher() )
            .maximumWeight( 50000 )
            .expireAfterWrite( Duration.ofMinutes( 30 ) )
            .recordStats()
            .build();

    public static final Cache<String, ValueWrapper<String>> RESOURCEPREP_CACHE =
            Caffeine.newBuilder()
            .weigher( new JIDWeigher() )
            .maximumWeight( 1000000 )
            .expireAfterWrite( Duration.ofMinutes( 30 ) )
            .recordStats()
            .build();

    /**
     * The largest input, in characters (UTF-16 code units), that {@link #nodeprep(String)}, {@link #domainprep(String)}
     * and {@link #resourceprep(String)} accept. A prepared part is at most 1023 bytes, but preparation can make its
     * input shorter, for example by composing characters or by removing characters that are mapped to nothing, so this
     * limit is larger than that. Longer input is refused before it is prepared or added to a cache.
     */
    static final int MAX_PREP_INPUT_LENGTH = 3 * 1023;

    private final String node;
    private final String domain;
    private final String resource;

    /**
     * Escapes the node portion of a JID according to "JID Escaping" (XEP-0106).
     * Escaping replaces characters prohibited by node-prep with escape sequences,
     * as follows:
     *
     * <table border="1" summary="Escaping rules">
     * <tr><td><b>Unescaped Character</b></td><td><b>Encoded Sequence</b></td></tr>
     * <tr><td>&lt;space&gt;</td><td>\20</td></tr>
     * <tr><td>"</td><td>\22</td></tr>
     * <tr><td>&amp;</td><td>\26</td></tr>
     * <tr><td>'</td><td>\27</td></tr>
     * <tr><td>/</td><td>\2f</td></tr>
     * <tr><td>:</td><td>\3a</td></tr>
     * <tr><td>&lt;</td><td>\3c</td></tr>
     * <tr><td>&gt;</td><td>\3e</td></tr>
     * <tr><td>@</td><td>\40</td></tr>
     * <tr><td>\</td><td>\5c</td></tr>
     * </table>
     *
     * A backslash is escaped only when it is followed by 20, 22, 26, 27, 2f, 3a, 3c, 3e, 40 or
     * 5c, so that it is not mistaken for the start of an escape sequence. Any other backslash is
     * left unchanged.
     *
     * This process is useful when the node comes from an external source that doesn't
     * conform to nodeprep. For example, a username in LDAP may be "Joe Smith". Because
     * the &lt;space&gt; character isn't a valid part of a node, the username should
     * be escaped to "Joe\20Smith" before being made into a JID (e.g. "joe\20smith@example.com"
     * after case-folding, etc. has been applied).
     *
     * Only the characters listed above are escaped. Other characters that node-prep prohibits,
     * such as tabs, line breaks or non-ASCII space characters, are left unchanged, as XEP-0106
     * does not allow them to be escaped.
     *
     * All node escaping and un-escaping must be performed manually at the appropriate
     * time; the JID class will not escape or un-escape automatically.
     *
     * XEP-0106 does not allow an escaped node to start or end with the escaped space (\20), and
     * defines no alternative representation. Therefore, a node that starts or ends with a space
     * cannot be escaped. This restriction applies to escaping only: a node that starts or ends
     * with \20 (for example, one created by other software) remains valid, and can be used in a
     * JID and unescaped.
     *
     * @param node the node.
     * @return the escaped version of the node.
     * @throws IllegalArgumentException if {@code node} starts or ends with a space.
     * @see <a href="http://xmpp.org/extensions/xep-0106.html">XEP-0106: JID Escaping</a>
     */
    public static String escapeNode(String node) {
        if (node == null) {
            return null;
        }
        if (node.startsWith(" ") || node.endsWith(" ")) {
            throw new IllegalArgumentException("The input '" + node + "' cannot be escaped: it starts or ends with a space, and XEP-0106 does not allow an escaped node to start or end with \\20.");
        }
        final StringBuilder buf = new StringBuilder(node.length() + 8);
        for (int i = 0, n = node.length(); i < n; i++) {
            final char c = node.charAt(i);
            switch (c) {
                case ' ':
                    buf.append("\\20");
                    break;
                case '"':
                    buf.append("\\22");
                    break;
                case '&':
                    buf.append("\\26");
                    break;
                case '\'':
                    buf.append("\\27");
                    break;
                case '/':
                    buf.append("\\2f");
                    break;
                case ':':
                    buf.append("\\3a");
                    break;
                case '<':
                    buf.append("\\3c");
                    break;
                case '>':
                    buf.append("\\3e");
                    break;
                case '@':
                    buf.append("\\40");
                    break;
                case '\\':
                    final int c2 = (i + 1 < n) ? node.charAt(i + 1) : -1;
                    final int c3 = (i + 2 < n) ? node.charAt(i + 2) : -1;
                    if ((c2 == '2' && (c3 == '0' || c3 == '2' || c3 == '6' || c3 == '7' || c3 == 'f')) ||
                        (c2 == '3' && (c3 == 'a' || c3 == 'c' || c3 == 'e')) ||
                        (c2 == '4' && c3 == '0') ||
                        (c2 == '5' && c3 == 'c')) {
                        buf.append("\\5c");
                    } else {
                        buf.append(c);
                    }
                    break;
                default:
                    buf.append(c);
            }
        }
        return buf.toString();
    }

    /**
     * Un-escapes the node portion of a JID according to "JID Escaping" (XEP-0106).
     * Escaping replaces characters prohibited by node-prep with escape sequences,
     * as follows:
     * <table border="1" summary="Escaped characters">
     * <tr><td><b>Unescaped Character</b></td><td><b>Encoded Sequence</b></td></tr>
     * <tr><td>&lt;space&gt;</td><td>\20</td></tr>
     * <tr><td>"</td><td>\22</td></tr>
     * <tr><td>&amp;</td><td>\26</td></tr>
     * <tr><td>'</td><td>\27</td></tr>
     * <tr><td>/</td><td>\2f</td></tr>
     * <tr><td>:</td><td>\3a</td></tr>
     * <tr><td>&lt;</td><td>\3c</td></tr>
     * <tr><td>&gt;</td><td>\3e</td></tr>
     * <tr><td>@</td><td>\40</td></tr>
     * <tr><td>\</td><td>\5c</td></tr>
     * </table>
     *
     * This process is useful when the node comes from an external source that doesn't
     * conform to nodeprep. For example, a username in LDAP may be "Joe Smith". Because
     * the &lt;space&gt; character isn't a valid part of a node, the username should
     * be escaped to "Joe\20Smith" before being made into a JID (e.g. "joe\20smith@example.com"
     * after case-folding, etc. has been applied).
     *
     * All node escaping and un-escaping must be performed manually at the appropriate
     * time; the JID class will not escape or un-escape automatically.
     *
     * @param node the escaped version of the node.
     * @return the un-escaped version of the node.
     * @see <a href="http://xmpp.org/extensions/xep-0106.html">XEP-0106: JID Escaping</a>
     */
    public static String unescapeNode(String node) {
        if (node == null) {
            return null;
        }
        char[] nodeChars = node.toCharArray();
        StringBuilder buf = new StringBuilder(nodeChars.length);
        for (int i = 0, n = nodeChars.length; i < n; i++) {
            compare:
            {
                char c = node.charAt(i);
                if (c == '\\' && i + 2 < n) {
                    char c2 = nodeChars[i + 1];
                    char c3 = nodeChars[i + 2];
                    if (c2 == '2') {
                        switch (c3) {
                            case '0':
                                buf.append(' ');
                                i += 2;
                                break compare;
                            case '2':
                                buf.append('"');
                                i += 2;
                                break compare;
                            case '6':
                                buf.append('&');
                                i += 2;
                                break compare;
                            case '7':
                                buf.append('\'');
                                i += 2;
                                break compare;
                            case 'f':
                                buf.append('/');
                                i += 2;
                                break compare;
                        }
                    } else if (c2 == '3') {
                        switch (c3) {
                            case 'a':
                                buf.append(':');
                                i += 2;
                                break compare;
                            case 'c':
                                buf.append('<');
                                i += 2;
                                break compare;
                            case 'e':
                                buf.append('>');
                                i += 2;
                                break compare;
                        }
                    } else if (c2 == '4') {
                        if (c3 == '0') {
                            buf.append("@");
                            i += 2;
                            break compare;
                        }
                    } else if (c2 == '5') {
                        if (c3 == 'c') {
                            buf.append("\\");
                            i += 2;
                            break compare;
                        }
                    }
                }
                buf.append(c);
            }
        }
        return buf.toString();
    }

    /**
     * Refuses input that is longer than any input a valid JID part is expected to be prepared from, before any work is
     * done on it.
     *
     * @param part the name of the JID part, used in the exception message.
     * @param input the raw value of the part.
     * @throws IllegalArgumentException if the input is longer than {@link #MAX_PREP_INPUT_LENGTH} characters.
     */
    private static void checkPrepInputLength(final String part, final String input) {
        if (input.length() > MAX_PREP_INPUT_LENGTH) {
            // The input itself is left out of the message, as it can be very large.
            throw new IllegalArgumentException(part + " cannot be longer than " + MAX_PREP_INPUT_LENGTH + " characters before preparation. Length is " + input.length() + " characters.");
        }
    }

    /**
     * Returns a JID part as it can be shown in an exception message: the part itself, or only its length when it is
     * longer than {@link #MAX_PREP_INPUT_LENGTH} characters.
     *
     * @param part the raw value of the part.
     * @return the part, or a description of its length.
     */
    private static String describePart(final String part) {
        return part.length() > MAX_PREP_INPUT_LENGTH ? "(" + part.length() + " characters)" : part;
    }

    /**
     * Returns a valid representation of a JID node, based on the provided
     * input. This method throws an {@link IllegalArgumentException} if the
     * provided argument cannot be represented as a valid JID node (e.g. if
     * StringPrepping fails).
     *
     * @param node
     *            The raw node value.
     * @return A String based JID node representation
     * @throws IllegalArgumentException
     *             if <code>node</code> is not a valid JID node.
     */
    public static String nodeprep(String node) {
        if (node == null) {
            return null;
        }
        checkPrepInputLength("Node", node);

        final ValueWrapper<String> cachedResult = NODEPREP_CACHE.get(node, k -> {
            try {
                final String answer = Stringprep.nodeprep(k);
                // Validate field is not greater than 1023 bytes. UTF-8 characters use one to four bytes.
                if ( answer.getBytes( StandardCharsets.UTF_8 ).length > 1023 ) {
                    return new ValueWrapper<>( new IllegalArgumentException("Node cannot be larger than 1023 bytes (after nodeprepping). Size is " + answer.getBytes( StandardCharsets.UTF_8 ).length + " bytes." ) );
                }

                if ( answer.equals( node ) ) {
                    return new ValueWrapper<>();
                } else {
                    return new ValueWrapper<>( answer );
                }
            }
            catch (Exception ex) {
                // register the failure in the cache (TINDER-24)
                return new ValueWrapper<>( ex );
            }
        });

        // This should only be possible if the computation can lead to a null value, which isn't the case in the implementation above.
        assert cachedResult != null;

        switch (cachedResult.getRepresentation()) {
            case USE_KEY:
                return node;

                case USE_VALUE:
                return cachedResult.getValue();

                case ILLEGAL:
                throw new IllegalArgumentException("The input '" + node + "' is not a valid JID node part: " + cachedResult.getExceptionMessage() );

                default:
                // should not occur.
                throw new IllegalStateException("The implementation of JID#nodeprep(String) is broken.");
        }
    }

    /**
     * Returns a valid representation of a JID domain part, based on the
     * provided input. This method throws an {@link IllegalArgumentException} if
     * the provided argument cannot be represented as a valid JID domain part
     * (e.g. if Stringprepping fails).
     *
     * As defined in RFC 6122, section 2.2, a single trailing label separator
     * (dot) is stripped before any other processing, and a domain that is empty
     * (after stripping, or after Nameprep) is not valid.
     *
     * @param domain
     *            The raw domain value.
     * @return A String based JID domain part representation
     * @throws IllegalArgumentException
     *             if <code>domain</code> is not a valid JID domain part.
     */
    public static String domainprep(String domain) {
        if (domain == null) {
            throw new IllegalArgumentException("Argument 'domain' cannot be null.");
        }
        checkPrepInputLength("Domain", domain);

        final ValueWrapper<String> cachedResult = DOMAINPREP_CACHE.get(domain, k -> {
            try {
                // Strip a single trailing label separator before any other processing (RFC 6122, section 2.2).
                String value = k;
                if (!value.isEmpty() && isLabelSeparator(value.charAt(value.length() - 1))) {
                    value = value.substring(0, value.length() - 1);
                }
                if (value.isEmpty()) {
                    return new ValueWrapper<>( new IllegalArgumentException("Domain cannot be empty." ) );
                }
                if (isLabelSeparator(value.charAt(value.length() - 1))) {
                    return new ValueWrapper<>( new IllegalArgumentException("Domain cannot end with an empty label." ) );
                }

                final String answer = Stringprep.nameprep(IDNA.toASCII(value), false);
                // Nameprep can map characters to nothing, which can leave an empty domain (RFC 6122, section 2.2).
                if ( answer.isEmpty() ) {
                    return new ValueWrapper<>( new IllegalArgumentException("Domain cannot be empty (after nameprepping)." ) );
                }
                // Validate field is not greater than 1023 bytes. UTF-8 characters use one to four bytes.
                if ( answer.getBytes( StandardCharsets.UTF_8 ).length > 1023 ) {
                    return new ValueWrapper<>( new IllegalArgumentException("Domain cannot be larger than 1023 bytes (after nameprepping). Size is " + answer.getBytes( StandardCharsets.UTF_8 ).length + " bytes." ) );
                }

                if ( answer.equals( domain ) ) {
                    return new ValueWrapper<>();
                } else {
                    return new ValueWrapper<>( answer );
                }
            }
            catch (Exception ex) {
                // register the failure in the cache (TINDER-24)
                return new ValueWrapper<>( ex );
            }
        });

        // This should only be possible if the computation can lead to a null value, which isn't the case in the implementation above.
        assert cachedResult != null;

        switch (cachedResult.getRepresentation()) {
            case USE_KEY:
                return domain;

                case USE_VALUE:
                return cachedResult.getValue();

                case ILLEGAL:
                throw new IllegalArgumentException("The input '" + domain + "' is not a valid JID domain part: " + cachedResult.getExceptionMessage() );

                default:
                // should not occur.
                throw new IllegalStateException("The implementation of JID#domainprep(String) is broken.");
        }
    }

    /**
     * Checks if a character is a label separator, as defined in RFC 3490, section 3.1.
     *
     * @param c the character to check.
     * @return true if the character is a label separator, otherwise false.
     */
    private static boolean isLabelSeparator(final char c)
    {
        return c == '\u002E' || c == '\u3002' || c == '\uFF0E' || c == '\uFF61';
    }

    /**
     * Returns a valid representation of a JID resource, based on the provided
     * input. This method throws an {@link IllegalArgumentException} if the
     * provided argument cannot be represented as a valid JID resource (e.g. if
     * StringPrepping fails).
     *
     * @param resource
     *            The raw resource value.
     * @return A String based JID resource representation
     * @throws IllegalArgumentException
     *             if <code>resource</code> is not a valid JID resource.
     */
    public static String resourceprep(String resource) {
        if (resource == null) {
            return null;
        }
        checkPrepInputLength("Resource", resource);

        final ValueWrapper<String> cachedResult = RESOURCEPREP_CACHE.get(resource, k -> {
            try {
                final String answer = Stringprep.resourceprep(resource);
                // Validate field is not greater than 1023 bytes. UTF-8 characters use one to four bytes.
                if ( answer.getBytes( StandardCharsets.UTF_8 ).length > 1023 ) {
                    return new ValueWrapper<>( new IllegalArgumentException("Resource cannot be larger than 1023 bytes (after resourceprepping). Size is " + answer.getBytes( StandardCharsets.UTF_8 ).length + " bytes." ) );
                }

                if ( answer.equals( resource ) ) {
                    return new ValueWrapper<>();
                } else {
                    return new ValueWrapper<>( answer );
                }
            }
            catch (Exception ex) {
                // register the failure in the cache (TINDER-24)
                return new ValueWrapper<>( ex );
            }
        });

        // This should only be possible if the computation can lead to a null value, which isn't the case in the implementation above.
        assert cachedResult != null;

        switch (cachedResult.getRepresentation()) {
            case USE_KEY:
                return resource;

                case USE_VALUE:
                return cachedResult.getValue();

                case ILLEGAL:
                throw new IllegalArgumentException("The input '" + resource + "' is not a valid JID resource part: " + cachedResult.getExceptionMessage() );

                default:
                // should not occur.
                throw new IllegalStateException("The implementation of JID#resourceprep(String) is broken.");
        }
    }

    /**
     * Constructs a JID from it's String representation.
     *
     * @param jid a valid JID.
     * @throws IllegalArgumentException if the JID is not valid.
     */
    public JID(String jid) {
        this(getParts(jid), false);
    }

    /**
     * Constructs a JID from it's String representation. This construction
     * allows the caller to specify if stringprep should be applied or not.
     *
     * @param jid
     *            a valid JID.
     * @param skipStringPrep
     *            <code>true</code> if stringprep should not be applied.
     * @throws IllegalArgumentException
     *             if the JID is not valid.
     */
    public JID(String jid, boolean skipStringPrep) {
        this(getParts(jid), skipStringPrep);
    }

    private JID(String[] parts, boolean skipStringPrep) {
        this(parts[0], parts[1], parts[2], skipStringPrep);
    }

    /**
     * Constructs a JID given a node, domain, and resource.
     *
     * @param node the node.
     * @param domain the domain, which must not be <code>null</code>.
     * @param resource the resource.
     * @throws NullPointerException if domain is <code>null</code>.
     * @throws IllegalArgumentException if the JID is not valid.
     */
    public JID(String node, String domain, String resource) {
        this(node, domain, resource, false);
    }

    /**
     * Constructs a JID given a node, domain, and resource being able to specify if stringprep
     * should be applied or not.
     *
     * @param node the node.
     * @param domain the domain, which must not be <code>null</code>.
     * @param resource the resource.
     * @param skipStringprep <code>true</code> if stringprep should not be applied.
     * @throws NullPointerException if domain is <code>null</code>.
     * @throws IllegalArgumentException if the JID is not valid.
     */
    public JID(String node, String domain, String resource, boolean skipStringprep) {
        if (domain == null) {
            throw new NullPointerException("Domain cannot be null");
        }
        if (skipStringprep) {
            this.node = node;
            this.domain = domain;
            this.resource = resource;
        } else {
            // Set node and resource to null if they are the empty string.
            if (node != null && node.equals("")) {
                node = null;
            }
            if (resource != null && resource.equals("")) {
                resource = null;
            }
            // Stringprep (node prep, resourceprep, etc).
            try {
                this.node = nodeprep(node);
                this.domain = domainprep(domain);
                this.resource = resourceprep(resource);
            } catch (Exception e) {
                StringBuilder buf = new StringBuilder();
                if (node != null) {
                    buf.append(describePart(node)).append("@");
                }
                buf.append(describePart(domain));
                if (resource != null) {
                    buf.append("/").append(describePart(resource));
                }
                throw new IllegalArgumentException("Illegal JID: " + buf, e);
            }
        }
    }

    /**
     * Returns a String array with the parsed node, domain and resource.
     * No Stringprep is performed while parsing the textual representation.
     *
     * @param jid the textual JID representation.
     * @return a string array with the parsed node, domain and resource.
     */
    static String[] getParts(String jid) {
        if (jid == null) {
            throw new IllegalArgumentException("Argument cannot be null.");
        }

        int slashIndex = jid.indexOf("/");
        int atIndex = jid.indexOf("@");
        // Correct for occurrences of 'at' characters that exist in the resource part (TINDER-47)
        if (slashIndex > -1 && atIndex > slashIndex) {
            atIndex = -1;
        }

        if (atIndex == 0) {
            throw new IllegalArgumentException("Existing at-character at the first character of"
                + " the string indicates that an empty node part is provided. This is illegal. Offending value: '" + jid + "'");
        }

        if (slashIndex == jid.length() - 1) {
            throw new IllegalArgumentException("Existing slash at the very end of the string indicates"
                + " that an empty resource part is provided. This is illegal. Offending value: '" + jid + "'");
        }

        // Node
        String node = null;
        if (atIndex > 0) {
            node = jid.substring(0, atIndex);
        }

        // Domain
        String domain;
        if (atIndex < 0) {
            if (slashIndex > 0) {
                domain = jid.substring(0, slashIndex);
            } else {
                domain = jid;
            }
        } else {
            if (slashIndex > 0) {
                domain = jid.substring(atIndex + 1, slashIndex);
            } else {
                domain = jid.substring(atIndex + 1);
            }
        }

        // Resource
        String resource;
        if (slashIndex + 1 > jid.length() || slashIndex < 0) {
            resource = null;
        } else {
            resource = jid.substring(slashIndex + 1);
        }

        final String[] parts = new String[3];
        parts[0] = node;
        parts[1] = domain;
        parts[2] = resource;
        return parts;
    }

    /**
     * Returns the node, or <code>null</code> if this JID does not contain node information.
     *
     * @return the node.
     */
    public String getNode() {
        return node;
    }

    /**
     * Returns the domain.
     *
     * @return the domain.
     */
    public String getDomain() {
        return domain;
    }

    /**
     * Returns the resource, or <code>null</code> if this JID does not contain resource information.
     *
     * @return the resource.
     */
    public String getResource() {
        return resource;
    }

    /**
     * Returns the String representation of the bare JID, which is the JID with
     * resource information removed. For example: <code>username@domain.com</code>
     *
     * @return the bare JID.
     */
    public String toBareJID() {
        final StringBuilder sb = new StringBuilder();
        if (this.node != null) {
            sb.append(this.node);
            sb.append('@');
        }
        sb.append(this.domain);
        return sb.toString();
    }

    /**
     * Returns the bare JID representation of this JID, which is the JID with
     * resource information removed. For example: <code>username@domain.com</code>
     *
     * @return the bare JID.
     * @see <a href="http://issues.igniterealtime.org/browse/TINDER-68">TINDER-68</a>
     */
    public JID asBareJID() {
        return new JID(this.node, this.domain, null, true);
    }

    /**
     * Returns the String representation of the full JID, for example:
     * <code>username@domain.com/mobile</code>.
     *
     * If no resource has been provided in the constructor of this object, an
     * IllegalStateException is thrown.
     *
     * @return the full JID.
     * @throws IllegalStateException
     *             If no resource was provided in the constructor used to create
     *             this instance.
     */
    public String toFullJID() {
        if (this.resource == null) {
            throw new IllegalStateException("This JID was instantiated "
                + "without a resource identifier. A full "
                + "JID representation is not available for: " + this);
        }
        final StringBuilder sb = new StringBuilder();
        if (this.node != null) {
            sb.append(this.node);
            sb.append('@');
        }
        sb.append(this.domain);
        sb.append('/');
        sb.append(this.resource);

        return sb.toString();
    }

    /**
     * Returns a String representation of the JID.
     *
     * @return a String representation of the JID.
     */
    public String toString() {
        final StringBuilder sb = new StringBuilder();
        if (this.node != null) {
            sb.append(this.node);
            sb.append('@');
        }
        sb.append(this.domain);
        if (this.resource != null) {
            sb.append('/');
            sb.append(this.resource);
        }

        return sb.toString();
    }

    public int hashCode() {
        return toString().hashCode();
    }

    public boolean equals(Object object) {
        if (!(object instanceof JID)) {
            return false;
        }
        if (this == object) {
            return true;
        }
        JID otherJID = (JID) object;
        // Node. If node isn't null, compare.
        if (node != null) {
            if (!node.equals(otherJID.node)) {
                return false;
            }
        }
        // Otherwise, otherJID.node must be null.
        else if (otherJID.node != null) {
            return false;
        }
        // Compare domain, which must be null.
        if (!domain.equals(otherJID.domain)) {
            return false;
        }
        // Resource. If resource isn't null, compare.
        if (resource != null) {
            return resource.equals(otherJID.resource);
        }
        // Otherwise, resource is null, so otherJID.resource needs to be as well to be equal.
        else return otherJID.resource == null;
    }

    public int compareTo(JID jid) {
        // Comparison order is domain, node, resource.
        int compare = domain.compareTo(jid.domain);
        if (compare == 0) {
            String myNode = node != null ? node : "";
            String hisNode = jid.node != null ? jid.node : "";
            compare = myNode.compareTo(hisNode);
        }
        if (compare == 0) {
            String myResource = resource != null ? resource : "";
            String hisResource = jid.resource != null ? jid.resource : "";
            compare = myResource.compareTo(hisResource);
        }
        return compare;
    }

    /**
     * Returns true if two JID's are equivalent. The JID components are compared using
     * the following rules:<ul>
     *      <li>Nodes are normalized using nodeprep (case insensitive).
     *      <li>Domains are normalized using IDNA and then nameprep (case insensitive).
     *      <li>Resources are normalized using resourceprep (case sensitive).</ul>
     *
     * These normalization rules ensure, for example, that
     * <code>User@EXAMPLE.com/home</code> is considered equal to <code>user@example.com/home</code>.
     *
     * @param jid1 a JID.
     * @param jid2 a JID.
     * @return true if the JIDs are equivalent; false otherwise.
     * @throws IllegalArgumentException if either JID is not valid.
     */
    public static boolean equals(String jid1, String jid2) {
        return new JID(jid1).equals(new JID(jid2));
    }
}
