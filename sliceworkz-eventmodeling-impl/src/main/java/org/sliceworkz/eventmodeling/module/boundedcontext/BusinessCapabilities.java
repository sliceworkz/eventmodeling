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
package org.sliceworkz.eventmodeling.module.boundedcontext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.sliceworkz.eventmodeling.capabilities.Audience;
import org.sliceworkz.eventmodeling.capabilities.BusinessCapability;
import org.sliceworkz.eventmodeling.capabilities.CapabilityDeclaration;
import org.sliceworkz.eventmodeling.capabilities.Channel;
import org.sliceworkz.eventmodeling.slices.Slice;

/**
 * What the feature slices of a bounded context offer outside the application's own screens, by the package of each slice.
 */
final class BusinessCapabilities {

	private final Map<String, BusinessCapability> byPackage;

	private BusinessCapabilities ( Map<String, BusinessCapability> byPackage ) {
		this.byPackage = Map.copyOf(byPackage);
	}

	Optional<BusinessCapability> of ( Class<?> component ) {
		return component == null ? Optional.empty() : Optional.ofNullable(byPackage.get(component.getPackageName()));
	}

	List<BusinessCapability> all ( ) {
		return byPackage.values().stream().sorted(Comparator.comparing(BusinessCapability::id)).toList();
	}

	/** Collects the declarations while the slices are configured. */
	static final class Declarations {

		private final Map<Slice<?>, Declaration> bySlice = new LinkedHashMap<>();

		CapabilityDeclaration of ( Slice<?> slice ) {
			return bySlice.computeIfAbsent(slice, Declaration::new);
		}

		/**
		 * @param context the name of the bounded context's interface, the first part of every id
		 * @param slices  every slice of this context, deployed on this instance or not
		 * @throws IllegalArgumentException naming everything that is wrong with the declarations
		 */
		BusinessCapabilities build ( String context, Collection<? extends Slice<?>> slices ) {
			List<String> problems = new ArrayList<>();
			Map<String, String> sliceById = new HashMap<>();
			Map<String, BusinessCapability> byPackage = new HashMap<>();
			bySlice.forEach((slice, declaration) -> {
				if ( declaration.offered.isEmpty() ) {
					problems.add("%s offers nothing: say to whom, forPersons(...), forIntegrations(...) or forAgents(...)".formatted(slice.name()));
				}
				String packageName = slice.getClass().getPackageName();
				List<String> neighbours = slices.stream().filter(other -> other.getClass() != slice.getClass())
						.filter(other -> other.getClass().getPackageName().equals(packageName)).map(Slice::name).sorted().toList();
				if ( !neighbours.isEmpty() ) {
					problems.add("%s shares package %s with %s, which it would open too: give it a package of its own".formatted(
							slice.name(), packageName, String.join(", ", neighbours)));
				}
				String id = kebab(context) + "/" + ( declaration.id == null ? kebab(slice.name()) : declaration.id );
				String other = sliceById.putIfAbsent(id, slice.name());
				if ( other != null ) {
					problems.add("%s and %s both have id %s".formatted(other, slice.name(), id));
				}
				byPackage.put(packageName, new BusinessCapability(id, slice.name(), slice.chapter(), declaration.offered));
			});
			if ( !problems.isEmpty() ) {
				throw new IllegalArgumentException("business capabilities cannot be offered as declared: " + String.join("; ", problems));
			}
			return new BusinessCapabilities(byPackage);
		}

	}

	private static final class Declaration implements CapabilityDeclaration {

		private final Slice<?> slice;
		private final Map<Audience, Set<Channel>> offered = new EnumMap<>(Audience.class);
		private String id;

		Declaration ( Slice<?> slice ) {
			this.slice = slice;
		}

		@Override
		public CapabilityDeclaration forPersons ( Channel channel, Channel... andThrough ) {
			return offer(Audience.PERSONS, channel, andThrough);
		}

		@Override
		public CapabilityDeclaration forIntegrations ( Channel channel, Channel... andThrough ) {
			return offer(Audience.INTEGRATIONS, channel, andThrough);
		}

		@Override
		public CapabilityDeclaration forAgents ( Channel channel, Channel... andThrough ) {
			return offer(Audience.AGENTS, channel, andThrough);
		}

		@Override
		public CapabilityDeclaration id ( String id ) {
			if ( id == null || !id.matches("[a-z0-9]+(-[a-z0-9]+)*") ) {
				throw new IllegalArgumentException("the capability id of %s must be in kebab case, not '%s'".formatted(slice.name(), id));
			}
			if ( this.id != null && !this.id.equals(id) ) {
				throw new IllegalArgumentException("%s declares two capability ids, '%s' and '%s'".formatted(slice.name(), this.id, id));
			}
			this.id = id;
			return this;
		}

		private CapabilityDeclaration offer ( Audience audience, Channel channel, Channel... andThrough ) {
			Set<Channel> channels = EnumSet.of(channel, andThrough);
			if ( audience == Audience.INTEGRATIONS && channels.contains(Channel.MCP) ) {
				throw new IllegalArgumentException("%s is offered to integrations through MCP: a program uses the API, an agent MCP".formatted(slice.name()));
			}
			Set<Channel> declared = offered.putIfAbsent(audience, channels);
			if ( declared != null && !declared.equals(channels) ) {
				throw new IllegalArgumentException("%s is offered to %s twice, differently: through %s and through %s".formatted(
						slice.name(), audience.name().toLowerCase(Locale.ROOT), declared, channels));
			}
			return this;
		}

	}

	private static String kebab ( String name ) {
		return name.replaceAll("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])", "-").toLowerCase(Locale.ROOT);
	}

}
