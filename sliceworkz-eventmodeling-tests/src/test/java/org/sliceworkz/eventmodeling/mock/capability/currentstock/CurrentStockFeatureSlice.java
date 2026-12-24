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
package org.sliceworkz.eventmodeling.mock.capability.currentstock;

import java.util.function.Consumer;

import org.sliceworkz.eventmodeling.boundedcontext.BoundedContextBuilder;
import org.sliceworkz.eventmodeling.mock.boundedcontext.Mock;
import org.sliceworkz.eventmodeling.slices.FeatureSlice;
import org.sliceworkz.eventmodeling.slices.Slice;

/** Declares whatever the test says, as if it were written here. */
@FeatureSlice ( chapter = "Capabilities" )
public class CurrentStockFeatureSlice implements Slice<Mock> {

	public static Consumer<BoundedContextBuilder<Mock>> declaration = builder -> { };

	/** What an endpoint of this slice hands a web server. */
	public static Runnable handler ( ) {
		return CurrentStockFeatureSlice::handle;
	}

	private static void handle ( ) { }

	@Override
	public void configureCommand ( BoundedContextBuilder<Mock> builder ) {
		declaration.accept(builder);
	}

	@Override
	public void configureQuery ( BoundedContextBuilder<Mock> builder ) {
		declaration.accept(builder);
	}

}
