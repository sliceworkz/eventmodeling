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
package org.sliceworkz.eventmodeling.commands;

import java.io.Serial;

/**
 * A request the domain refuses: what a command throws for a request that makes no sense ("the account does
 * not exist"), and what tells a rejection apart from a bug, which throws anything else.
 * <p>
 * It says why in a {@link BusinessMessage}: a code a front end words in the person's own language, the
 * arguments that fill it in, and an English fallback, which is also the exception's
 * {@linkplain #getMessage() message}. A refusal given as plain text is a message without a code, which a
 * front end shows as it is.
 * <p>
 * The message may hold personal data about the person asking, which is fine in the response they get.
 * Wherever it is kept, {@link #messageWithoutPersonalData()} is what to keep: the framework's monitoring
 * record does.
 */
public class BusinessException extends RuntimeException {

	@Serial
	private static final long serialVersionUID = 1L;

	private final BusinessMessage businessMessage;

	/**
	 * @param message why, in English, for nobody to translate
	 */
	public BusinessException ( String message ) {
		super(message);
		this.businessMessage = new BusinessMessage(null, null, message);
	}

	/**
	 * @param message why, to be worded by its code
	 */
	public BusinessException ( BusinessMessage message ) {
		super(require(message).text());
		this.businessMessage = message;
	}

	private static BusinessMessage require ( BusinessMessage message ) {
		if ( message == null ) {
			throw new IllegalArgumentException("a business exception needs the message saying why");
		}
		return message;
	}

	/**
	 * @return why, as a front end words it
	 */
	public BusinessMessage businessMessage ( ) {
		return businessMessage;
	}

	/**
	 * @return the message without its personal data, for whatever keeps it
	 */
	public String messageWithoutPersonalData ( ) {
		return businessMessage.withoutPersonalData().text();
	}

	public static void when ( boolean condition, String message ) {
		if ( condition ) {
			throw new BusinessException(message);
		}
	}

	public static void when ( boolean condition, BusinessMessage message ) {
		if ( condition ) {
			throw new BusinessException(message);
		}
	}

	public static void because ( String message ) {
		throw new BusinessException(message);
	}

	public static void because ( BusinessMessage message ) {
		throw new BusinessException(message);
	}

	/**
	 * Refuses a request that left out an input: the one {@linkplain BusinessMessage#required(String) generic
	 * message} for it, whatever the input.
	 *
	 * @param value the input
	 * @param field the input's name, as the front end knows it
	 */
	public static void whenMissing ( Object value, String field ) {
		if ( value == null || ( value instanceof CharSequence text && text.toString().isBlank() ) ) {
			throw new BusinessException(BusinessMessage.required(field));
		}
	}

}
