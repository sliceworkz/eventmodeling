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
package org.sliceworkz.eventmodeling.module.readmodels;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.sql.DataSource;

import org.sliceworkz.eventmodeling.mock.boundedcontext.MockDomainEvent;
import org.sliceworkz.eventmodeling.readmodels.sql.SqlReadModelProjector;
import org.sliceworkz.eventstore.events.Event;
import org.sliceworkz.eventstore.query.EventFilter;
import org.sliceworkz.eventstore.testing.AbstractEventStoreTest;
import org.sliceworkz.eventstore.testing.EventStoreBackend.Capability;
import org.sliceworkz.eventstore.testing.ForEachBackend;

/**
 * Instances of one deployment starting together on a database without the read model's tables all come up.
 *
 * <p>On PostgreSQL {@code CREATE TABLE IF NOT EXISTS} looks first and creates after, so of two sessions running it at
 * once the later one fails on a unique index of the catalogue, although the table it asked for is there.
 */
public class SqlReadModelTablesMadeTogetherTest extends AbstractEventStoreTest {

	private static final int INSTANCES = 8;
	private static final int ROUNDS = 15;

	@ForEachBackend(requires = Capability.RAW_STORAGE_ACCESS)
	void instancesStartingTogetherAllFindTheirTables ( ) throws Exception {
		DataSource database = dataSource().orElseThrow();
		try ( var instances = Executors.newFixedThreadPool(INSTANCES) ) {
			for ( int round = 0; round < ROUNDS; round++ ) {
				String prefix = "together" + round;
				CyclicBarrier together = new CyclicBarrier(INSTANCES);
				List<Future<?>> starts = new ArrayList<>();
				for ( int i = 0; i < INSTANCES; i++ ) {
					var readModel = new TwoTablesReadModel(database, prefix);
					starts.add(instances.submit(( ) -> {
						together.await();
						readModel.ensureTables();
						return null;
					}));
				}
				for ( Future<?> start : starts ) {
					start.get();
				}
			}
		} finally {
			try ( var connection = database.getConnection(); var statement = connection.createStatement() ) {
				for ( int round = 0; round < ROUNDS; round++ ) {
					statement.execute("DROP TABLE IF EXISTS together%1$d_first, together%1$d_second, together%1$d_projection_bookmark".formatted(round));
				}
			}
		}
	}

	private static class TwoTablesReadModel extends SqlReadModelProjector<MockDomainEvent> {

		TwoTablesReadModel ( DataSource dataSource, String prefix ) {
			super(dataSource, prefix);
		}

		@Override
		protected String[] createTables ( ) {
			return new String[] {
				"CREATE TABLE IF NOT EXISTS %s (id VARCHAR(255) PRIMARY KEY)".formatted(table("first")),
				"CREATE TABLE IF NOT EXISTS %s (id VARCHAR(255) PRIMARY KEY)".formatted(table("second"))
			};
		}

		@Override
		public EventFilter eventFilter ( ) {
			return EventFilter.matchAll();
		}

		@Override
		protected void project ( Event<MockDomainEvent> event ) {
		}
	}
}
