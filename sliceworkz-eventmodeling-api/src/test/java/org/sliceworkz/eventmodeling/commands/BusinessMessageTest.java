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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.sliceworkz.eventmodeling.commands.BusinessMessage.Argument;
import org.sliceworkz.eventmodeling.commands.BusinessMessage.Subject;
import org.sliceworkz.eventmodeling.rules.EnforcementLevel;
import org.sliceworkz.eventmodeling.rules.Evaluation;
import org.sliceworkz.eventmodeling.rules.RuleJudgement;
import org.sliceworkz.eventmodeling.rules.RuleJudgement.Verdict;
import org.sliceworkz.eventmodeling.rules.RuleViolation;
import org.sliceworkz.eventmodeling.rules.RuleViolationException;
import org.sliceworkz.eventstore.shredding.DataSubject;
import org.sliceworkz.eventstore.shredding.KeyId;
import org.sliceworkz.eventstore.shredding.Shreddable;

/**
 * Pins the value a front end words a message from: what the factories and withers accept, how the English
 * fallback is rendered without a locale, and where personal data goes — as it is in a response, sealed in a
 * stored violation, left out of whatever cannot be erased, and never into a log line.
 */
public class BusinessMessageTest {

	private static final DataSubject SARA = DataSubject.of("driver", "d-7");

	private static BusinessMessage usesStillThere ( ) {
		return BusinessMessage.of("uses-still-there", "{count} uses of the vehicle, of {driver} from {from} until {until}")
				.count("count", 2)
				.personal("driver", "Sara Peeters", SARA)
				.moment("from", Instant.parse("2026-12-20T09:15:00Z"))
				.date("until", LocalDate.of(2027, 1, 31));
	}

	@Test
	void theFallbackIsRenderedInEnglishWithoutALocale ( ) {
		assertEquals("2 uses of the vehicle, of Sara Peeters from 2026-12-20T09:15:00Z until 2027-01-31", usesStillThere().text());
		assertEquals("1250.50 EUR", BusinessMessage.of("cost", "{amount}").money("amount", new BigDecimal("1250.50"), "EUR").text());
		assertEquals("RESERVATION", BusinessMessage.of("kind", "{kind}").choice("kind", Kind.RESERVATION).text());
		assertEquals("a, 3", BusinessMessage.of("items", "{items}").list("items", List.of(Argument.text("a"), Argument.count(3))).text());
	}

	@Test
	void theChoicesOfAnEnumerationAreAListOfItsValues ( ) {
		BusinessMessage message = BusinessMessage.of("one-of", "{field} must be one of {choices}").field("field", "kind").choices("choices", Kind.values());
		assertEquals(new Argument.Items(java.util.Arrays.stream(Kind.values()).map(Argument::choice).toList()), message.arguments().get("choices"));
		assertTrue(message.text().endsWith(String.join(", ", java.util.Arrays.stream(Kind.values()).map(Enum::name).toList())));
	}

	@Test
	void aPlaceholderNoArgumentFillsShowsWhereItWasForgotten ( ) {
		assertEquals("from {from}", BusinessMessage.of("missing", "from {from}").text());
	}

	@Test
	void argumentsAreTypedForTheFrontEndToFormat ( ) {
		Map<String, Argument> arguments = usesStillThere().arguments();
		assertEquals(List.of("count", "driver", "from", "until"), List.copyOf(arguments.keySet()), "the arguments keep their order");
		assertEquals(new Argument.Count(2), arguments.get("count"));
		assertEquals(new Argument.Personal("Sara Peeters", Subject.of(SARA)), arguments.get("driver"));
		assertEquals(new Argument.Moment("2026-12-20T09:15:00Z"), arguments.get("from"));
		assertEquals(new Argument.Date("2027-01-31"), arguments.get("until"));
		assertEquals(new Argument.Choice("Kind", "RESERVATION"), Argument.choice(Kind.RESERVATION));
		assertEquals(new Argument.Field("effectiveFrom"), BusinessMessage.required("effectiveFrom").arguments().get("field"));
	}

	@Test
	void requiredIsOneMessageWhateverTheField ( ) {
		BusinessMessage required = BusinessMessage.required("effectiveFrom");
		assertEquals(BusinessMessage.REQUIRED, required.code());
		assertEquals("effectiveFrom is required", required.text());

		BusinessException missing = assertThrows(BusinessException.class, () -> BusinessException.whenMissing(" ", "buyer"));
		assertEquals(BusinessMessage.required("buyer"), missing.businessMessage());
		BusinessException.whenMissing("someone", "buyer");
	}

	@Test
	void theFactoriesAndWithersRefuseWhatAFrontEndCouldNotUse ( ) {
		assertThrows(IllegalArgumentException.class, () -> BusinessMessage.of("two words", "text"));
		assertThrows(IllegalArgumentException.class, () -> BusinessMessage.of(" ", "text"));
		assertThrows(IllegalArgumentException.class, () -> BusinessMessage.of("code", " "));
		assertThrows(IllegalArgumentException.class, () -> BusinessMessage.plain(null));
		assertThrows(IllegalArgumentException.class, () -> BusinessMessage.of("code", "text").text("not-a-name", "x"));
		assertThrows(IllegalArgumentException.class, () -> BusinessMessage.of("code", "text").text("name", " "));
		assertThrows(IllegalArgumentException.class, () -> BusinessMessage.of("code", "text").money("amount", BigDecimal.ONE, "euro"));
		assertThrows(IllegalArgumentException.class, () -> BusinessMessage.of("code", "text").personal("driver", "Sara", null));
	}

	@Test
	void theCanonicalConstructorReadsBackWhateverWasStored ( ) {
		BusinessMessage stored = new BusinessMessage(" ", null, null);
		assertNull(stored.code());
		assertEquals("", stored.fallback());
		assertTrue(stored.arguments().isEmpty());
	}

	@Test
	void aPlainMessageHasNoCodeAndIsShownAsItIs ( ) {
		BusinessException plain = new BusinessException("the driver is not active");
		assertNull(plain.businessMessage().code());
		assertEquals("the driver is not active", plain.businessMessage().text());
		assertEquals("the driver is not active", plain.getMessage());
	}

	@Test
	void personalDataIsLeftOutWhereItWouldBeKept ( ) {
		BusinessMessage without = usesStillThere().withoutPersonalData();
		assertEquals(new Argument.Omitted(Subject.of(SARA)), without.arguments().get("driver"));
		assertEquals("2 uses of the vehicle, of [personal data] from 2026-12-20T09:15:00Z until 2027-01-31", without.text());
		assertFalse(without.containsPersonalData());
		assertEquals("uses-still-there", without.code(), "the code and the other arguments stay");

		assertFalse(usesStillThere().toString().contains("Sara"), "a log line never carries the personal data: " + usesStillThere());
		BusinessException rejection = new BusinessException(usesStillThere());
		assertTrue(rejection.getMessage().contains("Sara Peeters"), "the person who asked is told");
		assertFalse(rejection.messageWithoutPersonalData().contains("Sara"));
	}

	@Test
	void personalDataIsSealedUnderItsSubjectWhereAnEventStoresIt ( ) {
		BusinessMessage sealed = usesStillThere().sealed();
		Argument driver = sealed.arguments().get("driver");
		assertEquals(new Argument.SealedPersonal(Shreddable.of("Sara Peeters", SARA)), driver);
		assertEquals(sealed, sealed.sealed(), "sealing twice changes nothing");
		assertEquals(usesStillThere(), sealed.opened(), "an opened message is what a response carries");

		BusinessMessage erased = new BusinessMessage("uses-still-there",
				Map.of("driver", new Argument.SealedPersonal(new Shreddable.Shredded<>(SARA, new KeyId("k-1")))), "of {driver}");
		assertEquals("of [erased]", erased.text());
		assertEquals(new Argument.Omitted(Subject.of(SARA)), erased.opened().arguments().get("driver"));
	}

	@Test
	void aMessageMadeOfPartsWordsEachPartByItsOwnCodeAndTreatsTheirPersonalDataAlike ( ) {
		BusinessMessage use = BusinessMessage.of("use-of-vehicle", "{kind} of {driver}").choice("kind", Kind.RESERVATION).personal("driver", "Sara Peeters", SARA);
		BusinessMessage uses = BusinessMessage.of("uses", "{count} uses: {uses}").count("count", 1).list("uses", List.of(Argument.message(use)));

		assertEquals("1 uses: RESERVATION of Sara Peeters", uses.text());
		assertTrue(uses.containsPersonalData());
		assertEquals("1 uses: RESERVATION of [personal data]", uses.withoutPersonalData().text());
		assertEquals(uses, uses.sealed().opened());
		Argument.Nested sealed = (Argument.Nested) ((Argument.Items) uses.sealed().arguments().get("uses")).items().get(0);
		assertEquals(new Argument.SealedPersonal(Shreddable.of("Sara Peeters", SARA)), sealed.message().arguments().get("driver"));
	}

	@Test
	void aMessageWithoutPersonalDataIsLeftAsItIs ( ) {
		BusinessMessage message = BusinessMessage.of("code", "{n}").count("n", 1);
		assertSame(message, message.sealed());
		assertSame(message, message.withoutPersonalData());
		assertSame(message, message.opened());
	}

	@Test
	void aRecordedViolationSealsItsMessageAndKeepsItsTextFreeOfPersonalData ( ) {
		RuleJudgement judgement = new RuleJudgement("no-exit-while-in-use", "A vehicle leaves the fleet only when unused.", EnforcementLevel.GUIDELINE,
				usesStillThere().text(), Verdict.ADVISED, null, null, usesStillThere(), null);

		RuleViolation recorded = judgement.recorded().orElseThrow();
		assertFalse(recorded.message().contains("Sara"), recorded.message());
		assertEquals(usesStillThere().sealed(), recorded.businessMessage());
		assertEquals(recorded, new RuleViolation(recorded.rule(), recorded.enforcementLevel(), recorded.disposition(), recorded.message(), null, usesStillThere()),
				"a violation built with an unsealed message seals it");
	}

	@Test
	void aRejectionWithPersonalDataSurvivesAProcessBoundary ( ) throws Exception {
		RuleJudgement judgement = new RuleJudgement("no-exit-while-in-use", "Statement.", EnforcementLevel.STRICTLY_ENFORCED,
				usesStillThere().text(), Verdict.BLOCKS, null, null, usesStillThere(), null);
		RuleViolationException rejection = new RuleViolationException(Evaluation.of(List.of(judgement)));

		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try ( ObjectOutputStream out = new ObjectOutputStream(bytes) ) {
			out.writeObject(rejection);
		}
		RuleViolationException copy;
		try ( ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())) ) {
			copy = (RuleViolationException) in.readObject();
		}
		assertEquals(usesStillThere(), copy.evaluation().judgements().get(0).businessMessage());
		assertFalse(copy.messageWithoutPersonalData().contains("Sara"), copy.messageWithoutPersonalData());
	}

	enum Kind { RESERVATION }

}
