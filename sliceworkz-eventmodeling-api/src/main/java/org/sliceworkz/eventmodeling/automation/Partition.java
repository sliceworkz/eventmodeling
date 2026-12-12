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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * One partition of an automation's work: the {@code index}-th of {@code count}.
 * <p>
 * A partitioned automation runs one processor per partition, each with its own bookmark and its own
 * lease, so the partitions proceed in parallel and spread over the instances of a deployment. Which
 * partition a todo item belongs to follows from its {@link PartitionedTodoItem#partitionKey() key}
 * alone: a hash of the key, taken modulo the count. The hash is part of the wire format — it decides
 * which processor's bookmark covers which items — so it is fixed: the first four bytes of the key's
 * SHA-256, read as an unsigned number.
 * <p>
 * <strong>The count is a power of two, from 1 to {@value #MAX_COUNT}.</strong> That keeps a key's
 * partitions under two counts related: the partition of a key under {@code 2n} is its partition under
 * {@code n}, or that plus {@code n}. Doubling the count therefore splits every partition in two and
 * mixes none of them, which keeps a change of the count easy to reason about. It does not make a change
 * safe while instances still run the old count; see {@link Automation#partitions()}.
 * <p>
 * A partition names its processor by the automation's name with {@code ~<index>of<count>} after it —
 * {@code SendInvoiceAutomation~2of4} — and the one partition of an unpartitioned automation by the
 * automation's name alone, so an automation that is not partitioned keeps the bookmark and the lease it
 * always had.
 *
 * @param index which partition, zero-based, below {@code count}
 * @param count how many partitions the automation has
 */
public record Partition ( int index, int count ) {

	/** The largest number of partitions an automation may declare. */
	public static final int MAX_COUNT = 64;

	private static final Partition WHOLE = new Partition(0, 1);

	private static final Pattern ID = Pattern.compile("^(.+)~(\\d{1,2})of(\\d{1,2})$");

	/**
	 * @throws IllegalArgumentException when the count is not a power of two from 1 to {@value #MAX_COUNT},
	 *         or the index is not below it
	 */
	public Partition {
		requireValidCount(count, "partition count");
		if ( index < 0 || index >= count ) {
			throw new IllegalArgumentException("partition index %d is out of range for %d partitions".formatted(index, count));
		}
	}

	/** The one partition of an automation that is not partitioned: every item. */
	public static Partition whole ( ) {
		return WHOLE;
	}

	/**
	 * Every partition of {@code count}, in index order.
	 *
	 * @throws IllegalArgumentException when the count is not a power of two from 1 to {@value #MAX_COUNT}
	 */
	public static List<Partition> all ( int count ) {
		requireValidCount(count, "partition count");
		return IntStream.range(0, count).mapToObj(index -> new Partition(index, count)).toList();
	}

	/** Whether this is the only partition, holding every item. */
	public boolean isWhole ( ) {
		return count == 1;
	}

	/**
	 * Whether an item with this key belongs to this partition.
	 *
	 * @throws IllegalArgumentException when the key is null
	 */
	public boolean contains ( String key ) {
		return indexOf(key, count) == index;
	}

	/**
	 * Which partition of {@code count} an item with this key belongs to.
	 *
	 * @throws IllegalArgumentException when the key is null, or the count is not a power of two from 1
	 *         to {@value #MAX_COUNT}
	 */
	public static int indexOf ( String key, int count ) {
		requireValidCount(count, "partition count");
		if ( key == null ) {
			throw new IllegalArgumentException("a partition key must not be null");
		}
		return (int) ( hashOf(key) & ( count - 1 ) );
	}

	/** The hash a key is partitioned on: the first four bytes of its SHA-256, unsigned. */
	static long hashOf ( String key ) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
			return ( ( digest[0] & 0xFFL ) << 24 ) | ( ( digest[1] & 0xFFL ) << 16 ) | ( ( digest[2] & 0xFFL ) << 8 ) | ( digest[3] & 0xFFL );
		} catch ( NoSuchAlgorithmException e ) {
			// every Java platform is required to provide SHA-256
			throw new IllegalStateException(e);
		}
	}

	/**
	 * The name of this partition's processor: the automation's name, followed by
	 * {@code ~<index>of<count>} unless this is the whole.
	 */
	public String idOf ( String automation ) {
		return isWhole() ? automation : "%s~%dof%d".formatted(automation, index, count);
	}

	/**
	 * Reads a processor name back: the automation's name and the partition, for a name made by
	 * {@link #idOf}; a name without a partition suffix is the whole of that automation.
	 *
	 * @return the automation and its partition, empty for a name ending in something that looks like a
	 *         partition but names none (an index not below its count, a count that is no power of two)
	 */
	public static Optional<Named> parse ( String id ) {
		if ( id == null || id.isBlank() ) {
			return Optional.empty();
		}
		Matcher matcher = ID.matcher(id);
		if ( !matcher.matches() ) {
			return Optional.of(new Named(id, WHOLE));
		}
		int index = Integer.parseInt(matcher.group(2));
		int count = Integer.parseInt(matcher.group(3));
		if ( !isValidCount(count) || index >= count ) {
			return Optional.empty();
		}
		return Optional.of(new Named(matcher.group(1), new Partition(index, count)));
	}

	/** An automation's name and one of its partitions, as read from a processor name. */
	public record Named ( String automation, Partition partition ) { }

	/** Whether {@code count} is a power of two from 1 to {@value #MAX_COUNT}. */
	public static boolean isValidCount ( int count ) {
		return count >= 1 && count <= MAX_COUNT && Integer.bitCount(count) == 1;
	}

	static void requireValidCount ( int count, String what ) {
		if ( !isValidCount(count) ) {
			throw new IllegalArgumentException("%s %d is invalid: it must be a power of two from 1 to %d".formatted(what, count, MAX_COUNT));
		}
	}

	@Override
	public String toString ( ) {
		return "%dof%d".formatted(index, count);
	}

}
