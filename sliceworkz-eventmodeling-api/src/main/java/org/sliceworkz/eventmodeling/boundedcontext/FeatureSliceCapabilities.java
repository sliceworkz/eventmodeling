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
package org.sliceworkz.eventmodeling.boundedcontext;

import java.util.List;
import java.util.Optional;

import org.sliceworkz.eventmodeling.capabilities.BusinessCapability;

public interface FeatureSliceCapabilities {

	<T> List<T> getDeployedFeatureSlices ( );

	<T> List<T> getUndeployedFeatureSlices ( );

	/**
	 * What the slices configured on this instance offer outside the application's own screens, by id. A slice declares it
	 * with {@link BoundedContextBuilder#capability()}, in the aspect that serves it, so an instance running other aspects
	 * does not know it.
	 */
	List<BusinessCapability> businessCapabilities ( );

	/**
	 * The capability a component is part of, by the convention that a slice is a package: {@code handler.getClass()} of
	 * an endpoint written as {@code this::get}, or the class of a tool.
	 *
	 * @param component the class of the component
	 * @return the capability of the slice in that very package; empty when that slice declared none, or there is no slice
	 */
	Optional<BusinessCapability> businessCapabilityOf ( Class<?> component );

}
