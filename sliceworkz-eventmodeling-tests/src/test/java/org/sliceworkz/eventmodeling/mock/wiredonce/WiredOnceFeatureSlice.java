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
package org.sliceworkz.eventmodeling.mock.wiredonce;

import java.util.List;

import org.sliceworkz.eventmodeling.mock.boundedcontext.Mock;
import org.sliceworkz.eventmodeling.slices.FeatureSlice;
import org.sliceworkz.eventmodeling.slices.Slice;

/** Wires what a REST slice does: something that refuses to be registered a second time. */
@FeatureSlice
public class WiredOnceFeatureSlice implements Slice<Mock> {

	/** Where the slice registers its "routes", refusing a duplicate as a web server does. */
	public interface Routes {
		void add ( String route );
		List<String> all ( );
	}

	@Override
	public void startCommand ( Mock boundedContext ) {
		boundedContext.port(Routes.class).add("POST /command");
	}

	@Override
	public void startQuery ( Mock boundedContext ) {
		boundedContext.port(Routes.class).add("GET /query");
	}

	@Override
	public void startAutomation ( Mock boundedContext ) {
		boundedContext.port(Routes.class).add("scheduler");
	}

	@Override
	public void startProjection ( Mock boundedContext ) {
		boundedContext.port(Routes.class).add("projection");
	}
}
