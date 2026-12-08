/**
 * Copyright (C) 2026 Ignite Realtime Foundation. All rights reserved.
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collection;
import java.util.function.UnaryOperator;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;
import org.xmpp.util.ValueWrapper;

import com.github.benmanes.caffeine.cache.Cache;

/**
 * Verifies that nodeprep, domainprep and resourceprep refuse input that is longer than
 * {@link JID#MAX_PREP_INPUT_LENGTH} before preparing or caching it, and still accept input up to that length that
 * prepares into a valid part.
 *
 * @see "TINDER-94: https://igniterealtime.atlassian.net/browse/TINDER-94"
 */
@RunWith(Parameterized.class)
public class JIDPrepInputLengthTest
{
	/**
	 * SOFT HYPHEN, which all three stringprep profiles map to nothing (RFC 3454, table B.1).
	 */
	private static final char MAPPED_TO_NOTHING = '\u00AD';

	@Parameters(name = "{0}")
	public static Collection<Object[]> data()
	{
		return Arrays.asList(new Object[][] {
			{ "nodeprep", (UnaryOperator<String>) JID::nodeprep, JID.NODEPREP_CACHE, repeat('a', 1023) },
			{ "domainprep", (UnaryOperator<String>) JID::domainprep, JID.DOMAINPREP_CACHE, domainOf1023Characters() },
			{ "resourceprep", (UnaryOperator<String>) JID::resourceprep, JID.RESOURCEPREP_CACHE, repeat('a', 1023) },
		});
	}

	@Parameter(0)
	public String name;

	@Parameter(1)
	public UnaryOperator<String> prep;

	@Parameter(2)
	public Cache<String, ValueWrapper<String>> cache;

	/**
	 * A valid prepared value of the largest allowed size, 1023 bytes.
	 */
	@Parameter(3)
	public String largestValidValue;

	/**
	 * Verifies that input of exactly the maximum length is prepared, when preparation makes it short enough.
	 */
	@Test
	public void testInputOfMaximumLengthIsAccepted()
	{
		// Setup test fixture.
		cache.invalidateAll();
		final String input = repeat(MAPPED_TO_NOTHING, JID.MAX_PREP_INPUT_LENGTH - largestValidValue.length()) + largestValidValue;

		// Execute system under test.
		final String result = prep.apply(input);

		// Verify result.
		assertEquals(name + " must accept input of the maximum length that prepares into a valid value.", largestValidValue, result);
	}

	/**
	 * Verifies that input one character over the maximum length is refused, even when preparation would make it short
	 * enough.
	 */
	@Test
	public void testInputOverMaximumLengthIsRefused()
	{
		// Setup test fixture.
		cache.invalidateAll();
		final String input = repeat(MAPPED_TO_NOTHING, JID.MAX_PREP_INPUT_LENGTH - largestValidValue.length() + 1) + largestValidValue;

		// Execute system under test.
		final IllegalArgumentException exception = assertThrows(name + " must refuse input that is longer than the maximum length.", IllegalArgumentException.class, () -> prep.apply(input));

		// Verify result.
		assertEquals(name + " must refuse the input for its length, before preparing it.",
			"cannot be longer than " + JID.MAX_PREP_INPUT_LENGTH + " characters before preparation. Length is " + input.length() + " characters.",
			exception.getMessage().substring(exception.getMessage().indexOf(' ') + 1));
	}

	/**
	 * Verifies that input over the maximum length is not added to the cache.
	 */
	@Test
	public void testInputOverMaximumLengthIsNotCached()
	{
		// Setup test fixture.
		cache.invalidateAll();
		final String input = repeat('a', JID.MAX_PREP_INPUT_LENGTH + 1);

		// Execute system under test.
		assertThrows(name + " must refuse input that is longer than the maximum length.", IllegalArgumentException.class, () -> prep.apply(input));

		// Verify result.
		assertNull(name + " must not add input that is refused for its length to the cache.", cache.getIfPresent(input));
	}

	/**
	 * Verifies that constructing a JID refuses a part that is longer than the maximum length, even when preparation
	 * would make it short enough.
	 */
	@Test
	public void testJIDWithPartOverMaximumLengthIsRefused()
	{
		// Setup test fixture.
		cache.invalidateAll();
		final String part = repeat(MAPPED_TO_NOTHING, JID.MAX_PREP_INPUT_LENGTH - largestValidValue.length() + 1) + largestValidValue;
		final String node = "nodeprep".equals(name) ? part : "juliet";
		final String domain = "domainprep".equals(name) ? part : "example.org";
		final String resource = "resourceprep".equals(name) ? part : "balcony";

		// Execute system under test.
		assertThrows("A JID whose part for " + name + " is longer than the maximum length must be refused.", IllegalArgumentException.class, () -> new JID(node, domain, resource));

		// Verify result.
		assertNull("A JID part that is refused for its length must not be added to the cache of " + name + ".", cache.getIfPresent(part));
	}

	/**
	 * Verifies that the exception thrown when constructing a JID with an over-long part gives the length of that part
	 * instead of the part itself.
	 */
	@Test
	public void testJIDRefusalMessageLeavesOutOverlongPart()
	{
		// Setup test fixture.
		cache.invalidateAll();
		final String part = repeat('a', JID.MAX_PREP_INPUT_LENGTH + 1);
		final String node = "nodeprep".equals(name) ? part : "juliet";
		final String domain = "domainprep".equals(name) ? part : "example.org";
		final String resource = "resourceprep".equals(name) ? part : "balcony";

		// Execute system under test.
		final IllegalArgumentException exception = assertThrows("A JID whose part for " + name + " is longer than the maximum length must be refused.", IllegalArgumentException.class, () -> new JID(node, domain, resource));

		// Verify result.
		assertFalse("The exception message must not contain the over-long part for " + name + ".", exception.getMessage().contains(part));
		assertTrue("The exception message must give the length of the over-long part for " + name + ".", exception.getMessage().contains("(" + part.length() + " characters)"));
	}

	/**
	 * Returns a string that consists of a character repeated a number of times.
	 */
	private static String repeat(final char c, final int count)
	{
		final char[] chars = new char[count];
		Arrays.fill(chars, c);
		return new String(chars);
	}

	/**
	 * Returns a valid domain of 1023 characters: sixteen labels of 63 characters, separated by dots.
	 */
	private static String domainOf1023Characters()
	{
		final StringBuilder domain = new StringBuilder();
		for (int i = 0; i < 16; i++) {
			if (i > 0) {
				domain.append('.');
			}
			domain.append(repeat('a', 63));
		}
		return domain.toString();
	}
}
