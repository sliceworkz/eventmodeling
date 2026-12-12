/*
 * Sliceworkz Event Modeling - an opinionated Event Modeling framework in Java
 * Copyright © 2025-2026 Sliceworkz / XTi (info@sliceworkz.org)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package org.sliceworkz.eventmodeling.automation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

class PartitionTest {

	@Test
	void theCountIsAPowerOfTwoFromOneToTheMaximum ( ) {
		for ( int count : new int[] { 1, 2, 4, 8, 16, 32, 64 } ) {
			assertTrue(Partition.isValidCount(count), "count " + count);
			assertEquals(count, Partition.all(count).size());
		}
		for ( int count : new int[] { -2, 0, 3, 6, 12, 65, 128 } ) {
			assertFalse(Partition.isValidCount(count), "count " + count);
			IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> Partition.all(count));
			assertTrue(refused.getMessage().contains("power of two"), refused.getMessage());
		}
	}

	@Test
	void theIndexIsBelowTheCount ( ) {
		assertThrows(IllegalArgumentException.class, () -> new Partition(-1, 4));
		assertThrows(IllegalArgumentException.class, () -> new Partition(4, 4));
		assertThrows(IllegalArgumentException.class, () -> new Partition(0, 3));
		assertEquals(List.of(new Partition(0, 4), new Partition(1, 4), new Partition(2, 4), new Partition(3, 4)), Partition.all(4));
	}

	@Test
	void theWholeHoldsEveryKey ( ) {
		Partition whole = Partition.whole();
		assertTrue(whole.isWhole());
		assertEquals(new Partition(0, 1), whole);
		IntStream.range(0, 200).forEach(i -> assertTrue(whole.contains("key-" + i)));
	}

	@Test
	void everyKeyIsInExactlyOnePartition ( ) {
		List<Partition> partitions = Partition.all(8);
		for ( int i = 0; i < 500; i++ ) {
			String key = "customer-" + i;
			assertEquals(1, partitions.stream().filter(p -> p.contains(key)).count(), key);
			assertTrue(partitions.get(Partition.indexOf(key, 8)).contains(key));
		}
	}

	@Test
	void doublingTheCountSplitsEveryPartitionInTwoAndMixesNone ( ) {
		for ( int count = 1; count < Partition.MAX_COUNT; count *= 2 ) {
			for ( int i = 0; i < 300; i++ ) {
				String key = "account-" + i;
				int before = Partition.indexOf(key, count);
				int after = Partition.indexOf(key, count * 2);
				assertTrue(after == before || after == before + count,
						"key %s: %d of %d became %d of %d".formatted(key, before, count, after, count * 2));
			}
		}
	}

	@Test
	void theKeysSpreadOverThePartitions ( ) {
		int[] counts = new int[4];
		IntStream.range(0, 4000).forEach(i -> counts[Partition.indexOf("item-" + i, 4)]++);
		for ( int count : counts ) {
			assertTrue(count > 850 && count < 1150, "a partition got " + count + " of 4000 keys");
		}
	}

	/**
	 * The hash decides which processor's bookmark covers which items, so it is wire format: pinned on
	 * known keys, a change to it fails here before it reaches a deployment.
	 */
	@Test
	void theHashIsTheFirstFourBytesOfTheSha256 ( ) {
		// SHA-256("abc") = ba7816bf..., SHA-256("") = e3b0c442...
		assertEquals(0xba7816bfL, Partition.hashOf("abc"));
		assertEquals(0xe3b0c442L, Partition.hashOf(""));
		assertEquals(0xba7816bfL & 3, Partition.indexOf("abc", 4));
		assertEquals(0xe3b0c442L & 63, Partition.indexOf("", 64));
	}

	@Test
	void aNullKeyIsRefused ( ) {
		assertThrows(IllegalArgumentException.class, () -> Partition.indexOf(null, 4));
		assertThrows(IllegalArgumentException.class, () -> new Partition(0, 4).contains(null));
	}

	@Test
	void aPartitionNamesItsProcessorAndIsReadBack ( ) {
		assertEquals("SendInvoiceAutomation", Partition.whole().idOf("SendInvoiceAutomation"));
		assertEquals("SendInvoiceAutomation~2of4", new Partition(2, 4).idOf("SendInvoiceAutomation"));
		assertEquals("2of4", new Partition(2, 4).toString());

		for ( Partition partition : Partition.all(16) ) {
			String id = partition.idOf("X");
			assertEquals(Optional.of(new Partition.Named("X", partition)), Partition.parse(id));
		}
		assertEquals(Optional.of(new Partition.Named("SendInvoiceAutomation", Partition.whole())), Partition.parse("SendInvoiceAutomation"));
	}

	@Test
	void aNameEndingInNoPartitionIsReadAsNone ( ) {
		assertEquals(Optional.empty(), Partition.parse("X~4of4"));
		assertEquals(Optional.empty(), Partition.parse("X~0of3"));
		assertEquals(Optional.empty(), Partition.parse(null));
		assertEquals(Optional.empty(), Partition.parse(" "));
		// not shaped as a partition at all: the whole of an automation by that name
		assertEquals(Optional.of(new Partition.Named("X~zof4", Partition.whole())), Partition.parse("X~zof4"));
	}

}
