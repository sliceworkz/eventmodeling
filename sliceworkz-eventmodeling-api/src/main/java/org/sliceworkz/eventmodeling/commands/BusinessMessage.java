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
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.sliceworkz.eventstore.shredding.DataSubject;
import org.sliceworkz.eventstore.shredding.Shreddable;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * What the domain tells a person about their request, in a form a front end words in the person's own
 * language: a {@link #code() code} naming the kind of message, the {@link #arguments() arguments} that fill it
 * in, typed so they can be formatted for the person's locale, and an English {@link #fallback() fallback}
 * for whoever does not know the code.
 * <p>
 * It is what a {@link BusinessException} says, what a command tells the actor about a violated
 * {@linkplain org.sliceworkz.eventmodeling.rules.BusinessRule business rule}
 * ({@link CommandContext#check(org.sliceworkz.eventmodeling.rules.BusinessRule, boolean, BusinessMessage)}),
 * and why an actor may not override one
 * ({@link org.sliceworkz.eventmodeling.rules.RuleCheck#overridableWhen(boolean, BusinessMessage)}):
 * <pre>{@code
 * BusinessException.when(!driver.active(), BusinessMessage.of("driver-not-active", "The driver {driver} is not active")
 *         .personal("driver", driver.name(), DataSubject.of("driver", driverId.value())));
 *
 * context.check(NO_EXIT_WHILE_IN_USE, !uses.isEmpty(),
 *         BusinessMessage.of("uses-still-there", "Vehicle Use still has {count} uses of the vehicle, the first from {from}")
 *             .count("count", uses.size())
 *             .moment("from", uses.getFirst().from()));
 * }</pre>
 *
 * <h2>The code and the fallback</h2>
 * The code is what a front end looks its wording up by, so it is wire format: renaming it is renaming every
 * translation of it. A single token without whitespace, such as {@code driver-not-active}; a rule's statement
 * needs no code of its own, since the rule's id already names it. A message without a code
 * ({@link #plain(String)}) is one nobody translates: a front end shows its fallback as it is.
 * <p>
 * The fallback is English and names the arguments it shows in braces ({@code "{driver} is not active"}).
 * {@link #text()} renders it, formatting every argument without a locale (ISO dates and moments, plain
 * numbers): it is what a log line, an agent and a front end that does not know the code read. A placeholder
 * no argument fills is rendered as it is written, which shows where it was forgotten.
 *
 * <h2>The arguments</h2>
 * Typed, so the front end formats them and the server never does: a {@link Argument.Date date} in the
 * person's way of writing dates, a {@link Argument.Moment moment} in their time zone, a
 * {@link Argument.Choice choice} as the label of an enumeration value, a {@link Argument.Field field} as the
 * label of an input field, a {@link Argument.Count count} chooses the plural, and a
 * {@link Argument.Nested message} is a part worded by its own code (each item of a list, say).  The values travel as strings
 * where JSON has no type for them (ISO dates and moments, decimals as written), so a front end receives them
 * the same whichever JSON mapper the deployment uses.
 *
 * <h2>Personal data</h2>
 * An argument that is personal data is declared as such, with the {@link DataSubject} it is about
 * ({@link #personal(String, String, DataSubject)}). What happens to it depends on where the message goes:
 * <ul>
 * <li>to the person who asked, in a response, it goes as it is: a response is transient;</li>
 * <li>into a stored event — a {@link org.sliceworkz.eventmodeling.rules.RuleViolation} recorded on the events
 *     a command raises — it is {@linkplain #sealed() sealed} as a {@link Shreddable} under its subject, so
 *     erasing the person makes it unreadable. That needs shredding configured on the context, exactly as
 *     any {@code Shreddable} does: without it the append fails rather than storing personal data in the
 *     clear. {@link #opened()} turns a message read back from history into the form a response carries,
 *     an erased value {@link Argument.Omitted omitted};</li>
 * <li>into the monitoring record (a {@code CommandRejected}) and wherever else it would be stored without
 *     a way to erase it, it is {@linkplain #withoutPersonalData() left out}: only its subject remains.</li>
 * </ul>
 * A message that holds a personal argument and is stored by the application itself, in an event of its
 * own, is stored {@link #sealed()} for the same reason.
 * <p>
 * A payload record: the canonical constructor reads back whatever was stored and refuses nothing, the
 * factories and withers check what they are given.
 *
 * @param code the kind of message, what a front end looks its wording up by; {@code null} for a message
 *             nobody translates
 * @param arguments what fills the message in, by name, in the order given
 * @param fallback the message in English, naming its arguments in braces
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BusinessMessage ( String code, Map<String, Argument> arguments, String fallback ) implements Serializable {

	@Serial
	private static final long serialVersionUID = 1L;

	/** The code of {@link #required(String)}. */
	public static final String REQUIRED = "required";

	private static final Pattern ARGUMENT_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9]*");
	private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z][A-Za-z0-9]*)\\}");

	public BusinessMessage {
		code = ( code == null || code.isBlank() ) ? null : code;
		fallback = ( fallback == null ) ? "" : fallback;
		Map<String, Argument> copy = new LinkedHashMap<>();
		if ( arguments != null ) {
			arguments.forEach((name, value) -> {
				if ( name != null && value != null ) {
					copy.put(name, value);
				}
			});
		}
		arguments = Collections.unmodifiableMap(copy);
	}

	/**
	 * A message a front end words by its code.
	 *
	 * @param code the kind of message: a single token, such as {@code driver-not-active}
	 * @param fallback the message in English, naming the arguments it shows in braces
	 * @return the message, without arguments yet
	 */
	public static BusinessMessage of ( String code, String fallback ) {
		if ( code == null || code.isBlank() || code.chars().anyMatch(Character::isWhitespace) ) {
			throw new IllegalArgumentException("a business message code is a single token without whitespace, such as 'driver-not-active', not '%s'".formatted(code));
		}
		return new BusinessMessage(code, Map.of(), requireFallback(fallback));
	}

	/**
	 * A message nobody translates: a front end shows it as it is.
	 *
	 * @param text the message, in English
	 * @return the message, without a code
	 */
	public static BusinessMessage plain ( String text ) {
		return new BusinessMessage(null, Map.of(), requireFallback(text));
	}

	/**
	 * The one message for an input that was left out, whatever the input: a front end words it once, with
	 * the input's label.
	 *
	 * @param field the input, by the name the front end knows it by (the request's property name)
	 * @return {@code "{field} is required"}, coded {@value #REQUIRED}
	 */
	public static BusinessMessage required ( String field ) {
		return of(REQUIRED, "{field} is required").field("field", field);
	}

	private static String requireFallback ( String fallback ) {
		if ( fallback == null || fallback.isBlank() ) {
			throw new IllegalArgumentException("a business message needs a fallback: the English text shown to whoever does not know its code");
		}
		return fallback;
	}

	/**
	 * @param name the argument's name, as the fallback and the translations name it
	 * @param argument the argument
	 * @return the message with that argument added, or replaced
	 */
	public BusinessMessage with ( String name, Argument argument ) {
		if ( name == null || !ARGUMENT_NAME.matcher(name).matches() ) {
			throw new IllegalArgumentException("a business message argument is named with letters and digits, starting with a letter, not '%s'".formatted(name));
		}
		if ( argument == null ) {
			throw new IllegalArgumentException("business message argument '%s' needs a value".formatted(name));
		}
		Map<String, Argument> added = new LinkedHashMap<>(arguments);
		added.put(name, argument);
		return new BusinessMessage(code, added, fallback);
	}

	/** Text shown as it is: a name, a number plate, an identifier. Personal data goes through {@link #personal}. */
	public BusinessMessage text ( String name, String value ) {
		return with(name, Argument.text(value));
	}

	/** A number of things, which a front end also chooses the plural by. */
	public BusinessMessage count ( String name, long value ) {
		return with(name, Argument.count(value));
	}

	/** A number with decimals. */
	public BusinessMessage number ( String name, BigDecimal value ) {
		return with(name, Argument.number(value));
	}

	/** A day, written the person's way. */
	public BusinessMessage date ( String name, LocalDate value ) {
		return with(name, Argument.date(value));
	}

	/** A moment, shown in the person's time zone. */
	public BusinessMessage moment ( String name, Instant value ) {
		return with(name, Argument.moment(value));
	}

	/** An amount of money in a currency (ISO 4217). */
	public BusinessMessage money ( String name, BigDecimal amount, String currency ) {
		return with(name, Argument.money(amount, currency));
	}

	/** A value of an enumeration, shown as its label: the type is the enumeration's simple name. */
	public BusinessMessage choice ( String name, Enum<?> value ) {
		return with(name, Argument.choice(value));
	}

	/** An input field, shown as its label: by the name the front end knows it by. */
	public BusinessMessage field ( String name, String field ) {
		return with(name, Argument.field(field));
	}

	/** Several arguments, shown as a list. */
	public BusinessMessage list ( String name, List<Argument> items ) {
		return with(name, Argument.list(items));
	}

	/** The values an enumeration offers, shown as a list of their labels: what a field must be one of. */
	public BusinessMessage choices ( String name, Enum<?>... values ) {
		if ( values == null ) {
			throw new IllegalArgumentException("a business message argument (choices) needs a value");
		}
		return list(name, java.util.Arrays.stream(values).map(Argument::choice).toList());
	}

	/** A message of its own inside this one, worded by its own code. */
	public BusinessMessage message ( String name, BusinessMessage message ) {
		return with(name, Argument.message(message));
	}

	/** Personal data about a data subject: see the class comment for where it goes and where it does not. */
	public BusinessMessage personal ( String name, String value, DataSubject subject ) {
		return with(name, Argument.personal(value, subject));
	}

	/**
	 * The message in English, every argument rendered without a locale: ISO dates and moments, plain numbers,
	 * an enumeration value by its name, personal data as it is (and {@code [erased]} or {@code [withheld]}
	 * where it cannot be read, {@code [personal data]} where it was left out).
	 *
	 * @return the fallback, filled in
	 */
	public String text ( ) {
		Matcher placeholders = PLACEHOLDER.matcher(fallback);
		StringBuilder text = new StringBuilder();
		while ( placeholders.find() ) {
			Argument argument = arguments.get(placeholders.group(1));
			placeholders.appendReplacement(text, Matcher.quoteReplacement(argument == null ? placeholders.group() : argument.text()));
		}
		placeholders.appendTail(text);
		return text.toString();
	}

	/**
	 * Whether this message says more than its text: a code to word it by, or arguments. A message that does
	 * not is plain text, and wherever the framework reports a message beside its text (a judgement, a
	 * recorded violation, an evaluation, the monitoring record) it reports none for it, exactly as before
	 * messages existed.
	 *
	 * @return whether it has a code or arguments
	 */
	public boolean structured ( ) {
		return code != null || !arguments.isEmpty();
	}

	/**
	 * @param message a message, or {@code null}
	 * @return the message when it is {@link #structured() structured}, {@code null} when it is plain text or absent
	 */
	public static BusinessMessage structuredOrNull ( BusinessMessage message ) {
		return ( message != null && message.structured() ) ? message : null;
	}

	/**
	 * @return whether an argument is personal data, sealed or not
	 */
	public boolean containsPersonalData ( ) {
		return arguments.values().stream().anyMatch(Argument::personalData);
	}

	/**
	 * The message as it may be stored where nothing can be erased: every personal argument replaced by an
	 * {@link Argument.Omitted} naming only its subject.
	 *
	 * @return the message without personal data; this message when it holds none
	 */
	public BusinessMessage withoutPersonalData ( ) {
		return mapArguments(Argument::withoutPersonalData);
	}

	/**
	 * The message as it is stored in an event: every personal argument sealed as a {@link Shreddable} under
	 * its subject. Sealing a message that is sealed already changes nothing.
	 *
	 * @return the message with its personal data sealed; this message when it holds none
	 */
	public BusinessMessage sealed ( ) {
		return mapArguments(Argument::sealed);
	}

	/**
	 * The message as a response carries it, read back from a stored event: a sealed argument whose value
	 * can be read becomes a personal argument again, one that was erased or is withheld from this reader
	 * becomes {@link Argument.Omitted}.
	 *
	 * @return the message as it can be sent; this message when it holds nothing sealed
	 */
	public BusinessMessage opened ( ) {
		return mapArguments(Argument::opened);
	}

	private BusinessMessage mapArguments ( UnaryOperator<Argument> mapping ) {
		if ( !containsPersonalData() ) {
			return this;
		}
		Map<String, Argument> mapped = new LinkedHashMap<>();
		arguments.forEach((name, argument) -> mapped.put(name, mapping.apply(argument)));
		return new BusinessMessage(code, mapped, fallback);
	}

	/**
	 * The code and the text without personal data, for a log line: a record's own rendering would print
	 * personal arguments.
	 */
	@Override
	public String toString ( ) {
		String text = withoutPersonalData().text();
		return ( code == null ) ? text : "[%s] %s".formatted(code, text);
	}

	/**
	 * The subject of a personal argument: a {@link DataSubject}, held in a form that survives Java
	 * serialization, as an exception carrying the message must.
	 */
	public record Subject ( String type, String id, String category ) implements Serializable {

		@Serial
		private static final long serialVersionUID = 1L;

		public static Subject of ( DataSubject subject ) {
			if ( subject == null ) {
				throw new IllegalArgumentException("personal data in a business message needs the data subject it is about");
			}
			return new Subject(subject.type(), subject.id(), subject.category());
		}

		public DataSubject dataSubject ( ) {
			return new DataSubject(type, id, category);
		}

		@Override
		public String toString ( ) {
			return "%s/%s/%s".formatted(type, id, category);
		}
	}

	/**
	 * A value that fills a {@link BusinessMessage} in, typed so a front end formats it for the person's
	 * locale. Stored and sent with a {@code type} property naming the kind; a front end that meets a kind it
	 * does not know shows the argument's text.
	 */
	@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
	@JsonSubTypes({
		@JsonSubTypes.Type(value = Argument.Text.class, name = "text"),
		@JsonSubTypes.Type(value = Argument.Count.class, name = "count"),
		@JsonSubTypes.Type(value = Argument.Decimal.class, name = "decimal"),
		@JsonSubTypes.Type(value = Argument.Date.class, name = "date"),
		@JsonSubTypes.Type(value = Argument.Moment.class, name = "moment"),
		@JsonSubTypes.Type(value = Argument.Money.class, name = "money"),
		@JsonSubTypes.Type(value = Argument.Choice.class, name = "choice"),
		@JsonSubTypes.Type(value = Argument.Field.class, name = "field"),
		@JsonSubTypes.Type(value = Argument.Items.class, name = "list"),
		@JsonSubTypes.Type(value = Argument.Nested.class, name = "message"),
		@JsonSubTypes.Type(value = Argument.Personal.class, name = "personal"),
		@JsonSubTypes.Type(value = Argument.SealedPersonal.class, name = "sealed-personal"),
		@JsonSubTypes.Type(value = Argument.Omitted.class, name = "omitted")
	})
	public sealed interface Argument extends Serializable {

		/**
		 * @return the argument in English, without a locale, as the fallback renders it
		 */
		String text ( );

		/**
		 * @return whether the argument is, or holds, personal data
		 */
		default boolean personalData ( ) {
			return false;
		}

		/** @return this argument with its personal data left out */
		default Argument withoutPersonalData ( ) {
			return this;
		}

		/** @return this argument with its personal data sealed */
		default Argument sealed ( ) {
			return this;
		}

		/** @return this argument with its sealed personal data opened */
		default Argument opened ( ) {
			return this;
		}

		static Argument text ( String value ) {
			return new Text(require(value, "text"));
		}

		static Argument count ( long value ) {
			return new Count(value);
		}

		static Argument number ( BigDecimal value ) {
			return new Decimal(require(value, "number").toPlainString());
		}

		static Argument date ( LocalDate value ) {
			return new Date(require(value, "date").toString());
		}

		static Argument moment ( Instant value ) {
			return new Moment(require(value, "moment").toString());
		}

		static Argument money ( BigDecimal amount, String currency ) {
			if ( currency == null || !currency.matches("[A-Z]{3}") ) {
				throw new IllegalArgumentException("an amount of money needs its ISO 4217 currency code, such as EUR, not '%s'".formatted(currency));
			}
			return new Money(require(amount, "amount").toPlainString(), currency);
		}

		static Argument choice ( Enum<?> value ) {
			require(value, "choice");
			return new Choice(value.getDeclaringClass().getSimpleName(), value.name());
		}

		static Argument choice ( String type, String value ) {
			return new Choice(require(type, "choice type"), require(value, "choice"));
		}

		static Argument field ( String name ) {
			return new Field(require(name, "field"));
		}

		static Argument list ( List<Argument> items ) {
			require(items, "list");
			if ( items.stream().anyMatch(java.util.Objects::isNull) ) {
				throw new IllegalArgumentException("a list argument holds no null item");
			}
			return new Items(items);
		}

		static Argument message ( BusinessMessage message ) {
			return new Nested(require(message, "message"));
		}

		static Argument personal ( String value, DataSubject subject ) {
			return new Personal(require(value, "personal data"), Subject.of(subject));
		}

		private static <T> T require ( T value, String what ) {
			if ( value == null || ( value instanceof String s && s.isBlank() ) ) {
				throw new IllegalArgumentException("a business message argument (%s) needs a value".formatted(what));
			}
			return value;
		}

		/** Text shown as it is. */
		record Text ( String value ) implements Argument {
			@Override public String text ( ) { return String.valueOf(value); }
		}

		/** A number of things; a front end also chooses the plural by it. */
		record Count ( long value ) implements Argument {
			@Override public String text ( ) { return Long.toString(value); }
		}

		/** A number with decimals, as written ({@code 1250.50}). */
		record Decimal ( String value ) implements Argument {
			@Override public String text ( ) { return String.valueOf(value); }
		}

		/** A day, ISO 8601 ({@code 2026-12-20}). */
		record Date ( String value ) implements Argument {
			@Override public String text ( ) { return String.valueOf(value); }
		}

		/** A moment, ISO 8601 in UTC ({@code 2026-12-20T09:15:00Z}); a front end shows it in the person's time zone. */
		record Moment ( String value ) implements Argument {
			@Override public String text ( ) { return String.valueOf(value); }
		}

		/** An amount, as written, in an ISO 4217 currency. */
		record Money ( String amount, String currency ) implements Argument {
			@Override public String text ( ) { return amount + " " + currency; }
		}

		/** A value of an enumeration: its type's simple name and the value's name, shown as its label. */
		record Choice ( String enumeration, String value ) implements Argument {
			@Override public String text ( ) { return String.valueOf(value); }
		}

		/** An input field, by the name the front end knows it by, shown as its label. */
		record Field ( String name ) implements Argument {
			@Override public String text ( ) { return String.valueOf(name); }
		}

		/** Several arguments, shown as a list. */
		record Items ( List<Argument> items ) implements Argument {

			public Items {
				items = ( items == null ) ? List.of() : List.copyOf(items.stream().filter(java.util.Objects::nonNull).toList());
			}

			@Override public String text ( ) {
				return String.join(", ", items.stream().map(Argument::text).toList());
			}

			@Override public boolean personalData ( ) {
				return items.stream().anyMatch(Argument::personalData);
			}

			@Override public Argument withoutPersonalData ( ) {
				return map(Argument::withoutPersonalData);
			}

			@Override public Argument sealed ( ) {
				return map(Argument::sealed);
			}

			@Override public Argument opened ( ) {
				return map(Argument::opened);
			}

			private Argument map ( UnaryOperator<Argument> mapping ) {
				if ( !personalData() ) {
					return this;
				}
				List<Argument> mapped = new ArrayList<>();
				items.forEach(item -> mapped.add(mapping.apply(item)));
				return new Items(mapped);
			}
		}

		/**
		 * A message of its own inside this one, worded by its own code: one part of a message made of parts, such
		 * as each item of a list ("a company car of {driver} from {from}"), whose word order differs per language.
		 */
		record Nested ( BusinessMessage message ) implements Argument {
			@Override public String text ( ) { return message == null ? "" : message.text(); }
			@Override public boolean personalData ( ) { return message != null && message.containsPersonalData(); }
			@Override public Argument withoutPersonalData ( ) { return personalData() ? new Nested(message.withoutPersonalData()) : this; }
			@Override public Argument sealed ( ) { return personalData() ? new Nested(message.sealed()) : this; }
			@Override public Argument opened ( ) { return personalData() ? new Nested(message.opened()) : this; }
		}

		/** Personal data about a subject, as it is: in a response. */
		record Personal ( String value, Subject subject ) implements Argument {
			@Override public String text ( ) { return String.valueOf(value); }
			@Override public boolean personalData ( ) { return true; }
			@Override public Argument withoutPersonalData ( ) { return new Omitted(subject); }
			@Override public Argument sealed ( ) { return new SealedPersonal(Shreddable.of(value, subject.dataSubject())); }
		}

		/**
		 * Personal data as an event stores it: sealed under its subject, unreadable once the subject is erased.
		 * Never sent as it is: {@link BusinessMessage#opened()} turns it into what a response carries.
		 */
		record SealedPersonal ( Shreddable<String> value ) implements Argument {

			@Override public String text ( ) {
				if ( value == null ) {
					return "[personal data]";
				}
				return value.isShredded() ? "[erased]" : value.isWithheld() ? "[withheld]" : value.orElse("[personal data]");
			}

			@Override public boolean personalData ( ) { return true; }

			@Override public Argument withoutPersonalData ( ) {
				return new Omitted(value == null ? null : Subject.of(value.subject()));
			}

			@Override public Argument opened ( ) {
				if ( value == null ) {
					return new Omitted(null);
				}
				Subject subject = Subject.of(value.subject());
				return value.isPresent() ? new Personal(value.orElse(null), subject) : new Omitted(subject);
			}
		}

		/** Personal data left out: where it would be stored without a way to erase it, or after it was erased. */
		record Omitted ( Subject subject ) implements Argument {
			@Override public String text ( ) { return "[personal data]"; }
		}
	}

}
