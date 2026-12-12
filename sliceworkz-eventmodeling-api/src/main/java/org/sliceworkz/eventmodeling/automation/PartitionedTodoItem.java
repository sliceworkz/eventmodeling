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

/**
 * A todo item that says which partition of a partitioned automation it belongs to.
 * <p>
 * An automation that declares more than one {@link Automation#partitions() partition} runs one
 * processor per partition, and each takes from the todo list only the items whose key hashes into its
 * own partition ({@link Partition#contains(String)}). So every item of such an automation's todo list
 * has to name its key, and the key decides what is ordered with what: items with the same key always
 * land in the same partition and are handled one after the other, in the order
 * {@link TodoListReadModel#streamItems} returns them; items with different keys may be handled at the
 * same moment by different partitions.
 * <p>
 * The key must be <strong>stable</strong>: derived from what the item is about (a customer, an
 * account, a screen), never from when it arrived or how far the list got, since an item whose key
 * changes between two reads may be handled by two partitions. Use the id of the entity whose items must
 * stay in order, and nothing narrower. An item of a todo list read by a partitioned automation that does
 * not implement this, or answers a null key, fails the batch with an {@link IllegalStateException}.
 */
public interface PartitionedTodoItem {

	/**
	 * The key this item is partitioned on: items with the same key are handled by the same partition, in
	 * order.
	 *
	 * @return the key, never null
	 */
	String partitionKey ( );

}
