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
package org.sliceworkz.eventmodeling.events;

import java.util.Objects;
import java.util.Optional;

/**
 * Where a flow entered from outside: over which channel, and through which application on it, so that the work of one
 * application can be told from another's. Written {@code UI/back-office}, {@code API/fleet-data/v1},
 * {@code MCP/fines-desk}.
 * <p>
 * Carried along by every step of the flow, with its correlation id: an automation that works on what came in through an
 * API says that API too, while its own {@link Tracing#channel()} says it is an automation.
 *
 * @param channel the channel
 * @param application the application on it, by a name that stays the same; {@code null} when it is not known
 */
public record Entry ( Channel channel, String application ) {

	/** The ways into a deployment from outside. */
	public enum Channel {
		/** A web application of the deployment's own, with somebody signed in. */
		UI,
		/** An API opened to programs from outside. */
		API,
		/** An MCP server, for AI agents. */
		MCP
	}

	public Entry {
		Objects.requireNonNull(channel, "an entry needs a channel");
		application = application == null || application.isBlank() ? null : application.strip();
	}

	/** Through a web application: {@code Entry.ui("back-office")}. */
	public static Entry ui ( String application ) {
		return new Entry(Channel.UI, application);
	}

	/** Through an API: {@code Entry.api("fleet-data/v1")}. */
	public static Entry api ( String application ) {
		return new Entry(Channel.API, application);
	}

	/** Through an MCP server: {@code Entry.mcp("fines-desk")}. */
	public static Entry mcp ( String server ) {
		return new Entry(Channel.MCP, server);
	}

	/** Reads what {@link #toString()} wrote; empty for anything else, so a tag nobody understands stops no reader. */
	public static Optional<Entry> parse ( String text ) {
		if ( text == null ) {
			return Optional.empty();
		}
		int slash = text.indexOf('/');
		String name = slash < 0 ? text : text.substring(0, slash);
		for ( Channel channel : Channel.values() ) {
			if ( channel.name().equals(name) ) {
				return Optional.of(new Entry(channel, slash < 0 ? null : text.substring(slash + 1)));
			}
		}
		return Optional.empty();
	}

	@Override
	public String toString ( ) {
		return application == null ? channel.name() : channel.name() + "/" + application;
	}

}
