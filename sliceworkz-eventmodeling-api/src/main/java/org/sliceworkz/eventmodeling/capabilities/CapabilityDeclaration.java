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
package org.sliceworkz.eventmodeling.capabilities;

/**
 * Says what the feature slice being configured offers outside the application's own screens:
 * <pre>{@code
 * public void configureQuery ( BoundedContextBuilder<VehicleCare> builder ) {
 *     builder.capability().forPersons(API).forIntegrations(API).forAgents(API, MCP);
 *     builder.readmodel(CurrentMileageReadModel.class).live();
 * }
 * }</pre>
 * Declare it in the {@code configure...} method of the aspect that serves the slice's endpoints and tools, so it is known
 * wherever they are. Saying the same twice is harmless; saying two things is an {@code IllegalArgumentException}.
 */
public interface CapabilityDeclaration {

	/** Offered to people, each acting as themselves. */
	CapabilityDeclaration forPersons ( Channel channel, Channel... andThrough );

	/** Offered to programs linked to an organisation: through the API, since a program has no use for MCP. */
	CapabilityDeclaration forIntegrations ( Channel channel, Channel... andThrough );

	/** Offered to the AI agents of an organisation. */
	CapabilityDeclaration forAgents ( Channel channel, Channel... andThrough );

	/**
	 * Keeps the id a renamed slice had, since keys name it.
	 *
	 * @param id the slice's part of the id, in kebab case; the bounded context's part stays
	 */
	CapabilityDeclaration id ( String id );

}
