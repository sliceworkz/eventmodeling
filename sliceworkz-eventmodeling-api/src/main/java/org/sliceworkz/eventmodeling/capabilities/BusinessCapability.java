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

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * What a feature slice offers outside the application's own screens: to whom, and through what. Declared by the slice
 * with {@link CapabilityDeclaration}; a slice that declares none is offered to nobody.
 * <p>
 * Not to be confused with the capabilities of a bounded context ({@code ApplicationCapabilities} and its siblings), which
 * are what the holder of a reference may call.
 * <p>
 * The framework records it and says which one a component belongs to; it opens nothing. Serving APIs and MCP servers,
 * and deciding what a key may use, is for what is built on it.
 *
 * @param id      {@code <context>/<slice>} in kebab case, {@code vehicle-care/current-mileage}: what a key's grant names, so
 *                wire format. Fix it with {@link CapabilityDeclaration#id(String)} when the slice is renamed
 * @param slice   the name of the slice
 * @param chapter the chapter of the slice, to group by; no part of the id, so a slice moves freely
 * @param offered the channels per audience it is offered to
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BusinessCapability ( String id, String slice, String chapter, Map<Audience, Set<Channel>> offered ) {

	public BusinessCapability {
		Map<Audience, Set<Channel>> copy = new EnumMap<>(Audience.class);
		if ( offered != null ) {
			offered.forEach((audience, channels) -> {
				if ( channels != null && !channels.isEmpty() ) {
					copy.put(audience, Collections.unmodifiableSet(EnumSet.copyOf(channels)));
				}
			});
		}
		offered = Collections.unmodifiableMap(copy);
	}

	public boolean offeredTo ( Audience audience, Channel channel ) {
		return offered.getOrDefault(audience, Set.of()).contains(channel);
	}

	public boolean offeredThrough ( Channel channel ) {
		return offered.values().stream().anyMatch(channels -> channels.contains(channel));
	}

}
