# Where a validation goes

Every validation answers one of three questions: *can this data be said at all* (structure), *is this
request well-formed* (input), and *does history permit it* (invariants). The framework has one place
for each, and most validation bugs are a check written in the wrong one — usually a check that runs
against events that already exist.

That is the rule the whole page hangs on: **a validation runs before events exist, or never.** The
write path validates; the read path accepts. An event that was appended is a fact, and code that reads
facts — a payload record's constructor, an upcaster, a projection, a translator — is not being asked
for an opinion. A rule enforced on the read path does not reject bad data, because the data is already
there; it rejects *your ability to read it*, which is strictly worse.

Each step below runs later than the one before it and can guard something the earlier ones cannot.
This page is the decision guide, a sibling of [CHOOSING-A-READ-MODEL.md](CHOOSING-A-READ-MODEL.md);
where a step touches read models, it links there rather than restating it.

---

## 1. Value objects — validity that travels with the data

```java
// carried inside event payloads → the canonical constructor must accept anything ever stored
public record EmailAddress ( String value ) {
    public static EmailAddress of ( String raw ) {
        if ( raw == null || !raw.contains("@") ) { throw new IllegalArgumentException("not an email: " + raw); }
        return new EmailAddress(raw.strip().toLowerCase());
    }
}

// never persisted (a read model's answer, a command's parameter) → validate as hard as you like
public record AccountDetails ( String accountId, String customerId, LocalDate openDate ) {
    public AccountDetails {
        if ( accountId == null || customerId == null || openDate == null ) {
            throw new IllegalArgumentException("all fields are required");
        }
    }
}
```

A record with a validating static factory gives you the guarantee you want from a value object — an
instance implies the rules held — and it is where *normalisation* belongs too (trim, lowercase), so
that equality and tag matching see one spelling. `Entity.id(...)` in the API is the in-tree shape: an
`EntityId` record is a plain carrier, and the `Entity` it belongs to does the stripping and rejects a
blank value, so the rule lives in one place per kind of entity and the record stays lenient.

**The split matters: where the record is carried inside an event payload, the canonical constructor
must stay lenient.** Jackson reconstructs payload records *through the canonical constructor* on every
read of history. A compact constructor that throws turns a tightened rule into a poison event: the
first legacy event that fails the new rule becomes an `EventDeserializationException` — never
retryable, surfaced from whatever read touches it, and through a `Projector` it stops the read model
cold. Nothing fails when you add the rule; it fails months later, on data that was valid when written.
The eventstore's own `Tag` states the principle in its javadoc: the constructor rejects, but `parse` —
the read path — deliberately stays lenient, "because it has to keep reading tags written before this
was enforced".

For a record nothing ever persists, the strict compact constructor is fine and better — take the hard
guarantee where it costs nothing.

*Costs:* with the lenient constructor, an instance only implies validity when it came from the
factory. `AbstractBoundedContextArchUnitTest.valueObjectsShouldBeCreatedViaFactoryMethods()` closes
that gap — a record exposing a static factory must not have its constructor called from outside — and
extending that test class is how an application inherits the rule.

## 2. Reject the malformed request — before any history is read

```java
public OpenAccountCommand ( CustomerId customerId, BigDecimal initialDeposit ) {
    if ( customerId == null )                              { throw new IllegalArgumentException("customerId is required"); }
    if ( initialDeposit.signum() < 0 )                     { throw new IllegalArgumentException("initial deposit cannot be negative"); }
    this.customerId = customerId;
    this.initialDeposit = initialDeposit;
}
```

Input validation is about the request, not the world: no event history can make a null account id
acceptable. It belongs in the command's constructor (or the top of `execute`, before
`decisionModels(...)`), so a malformed request costs nothing — no projection, no append, no
`CommandFailed` that anyone needs to alert on. `IllegalArgumentException` is the right type: the
caller sent garbage, and retrying the identical request can never succeed.

The tags an event is stored with are part of the request too. An event that states its own tags
(the eventstore's `Tagged`) declares how many it must carry per key, and a command that raises it
without a tag its payload does not hold — a channel, an entity the event is about but does not carry —
fails with `IllegalArgumentException` where it raised the event, before anything is appended. Without
the requirement that mistake is silent: the event is stored, matches no consistency boundary that
selects by the missing tag, and a later decision that should have conflicted is admitted.

If the check needs a value object anyway, step 1 already did the work — a constructor taking
`EmailAddress` instead of `String` cannot receive a malformed email.

**Say why in a form a front end can word.** A rejection is shown to a person in their own language, so
give it a `BusinessMessage` — a code, typed arguments, an English fallback — rather than text written
in one language: `BusinessException.when(closed, BusinessMessage.of("period-closed", "Period {month} is
closed").text("month", month))`. An input left out is always the same message,
`BusinessException.whenMissing(value, "field")`, which a front end words once with the field's label.
[BUSINESS-RULES.md](BUSINESS-RULES.md), section 12, has the details and what happens to personal data
in a message.

## 3. Business rules — decide on a decision model, let the append re-check

```java
@Override
public void execute ( CommandContext<BankingEvent, BankingEvent> context ) {

    var period = new ActivePeriodDecisionModel(accountId);
    var result = context.decisionModels(period);          // projects the model AND pins the boundary

    BusinessException.when(!period.accountExists(),                 "Account does not exist");
    BusinessException.when(period.isPeriodClosed(),                 "Period " + period.activeMonth() + " is closed");
    BusinessException.when(period.balance().compareTo(amount) < 0,  "Insufficient balance");

    result.raiseEvent(new MoneyWithdrawn(accountId, period.activeMonth(), amount, description), tags);
}
```

**Not every rule is a plain no.** A rule people may break under conditions — an overdraft a teller
may grant, a large deposit that goes through once explained, advice that never blocks — is a
*behavioral* business rule with an SBVR enforcement level. It is checked with
`context.check(rule, violated, message)` instead of thrown, judged by the kernel after the command
ran, overridable where its level allows and the command authorizes the actor, and previewable with
`evaluate(...)` before anything is submitted. [BUSINESS-RULES.md](BUSINESS-RULES.md) is that guide.
Keep `BusinessException` for what makes no sense at all (the account does not exist, the period is
closed): no override can make it meaningful. The banking example's `WithdrawCommand` shows the two
side by side — its balance check above is the `no-overdraft` rule there.

This is where invariants live, and the shape is always the same three lines: **select decision models,
check, raise.** A `DecisionModel` is a projection the command instantiates inline — `eventFilter()`
scoped by tags to the entity, `when(...)` folding state, accessors for the checks
(`ActivePeriodDecisionModel` in the banking example is the one to copy, including the savepoint
`initQuery()` that bounds its replay).

What makes this more than a lookup: `context.decisionModels(...)` puts the events the model was
projected from **inside the command's consistency boundary**. The optimistic-lock filter is the union
of *every* query the models were actually read with — each `eventFilter()`, and the `initQuery()` of a
savepoint model, since "the newest savepoint is X" is as much a fact the command decided on as the
movements after it — and it travels with the append, so the DCB check at append time re-asks exactly
the question the command decided on. You do not widen a model's `eventFilter()` to get that: the
framework locks both queries, and the savepoint pattern's rule that the two name disjoint event types
stands. Three distinct failures come
out of this step, and they want different responses:

| | thrown by | means | retry? |
|---|---|---|---|
| `IllegalArgumentException` | the command, before any read | the request is malformed | never |
| `BusinessException` | the command, after projecting | history says no | never — the answer *is* no |
| `OptimisticLockingException` | the append | new relevant facts since the decision | yes — re-execute, which re-projects and re-decides (`Execution.retrying()` is that loop, with bounded attempts) |

All three reach the caller; the kernel additionally emits one event per outcome for observers —
`CommandRejected` (the reason, nothing else), `CommandFailedOnOptimisticLocking`, and `CommandFailed`
(type, message and stack trace) — so a rejected command is visible without being anybody else's
failure, and a dashboard can alert on failures and chart rejections. A rule rejection is a
`BusinessException`, never an `IllegalStateException`: the API ships it (with the
`when(condition, message)` helper) precisely so a rule rejection is distinguishable from a bug in a
catch block and in the observability record, where an `IllegalStateException` is reported as a
`CommandFailed` with a stack trace, since the kernel cannot tell it from a bug. The banking example's
`WithdrawCommand`, `DepositCommand` and `CloseMonthCommand` are written this way. A behavioral rule the
kernel rejects on is a `BusinessException` too (`RuleViolationException`), so all of this holds for it.

**A rule that needs no history needs no decision model.** `noDecisionModels()` is the greppable
declaration that this command's append needs no guard, and it is what hands the command the
`CommandResult` to raise its events on. A command that calls neither `decisionModels(...)` nor
`noDecisionModels()` is taken to have decided on nothing — it has no result to raise events on, so it
raised none, and its execution appends nothing (a command that reads, finds nothing to do and returns).

*Costs:* one projection per execution, bounded the same way a live read model is — by tags and a
savepoint (`initQuery()`), per the read-model ladder's step 2. An `until` on a model's filter is a
business statement — "only what was recorded up to the close of the period counts" — and it reaches
the boundary as such: once that point lies before the command's own boundary, nothing appended later
can match it, so the item adds nothing to the check. Use it for a fact that is closed, never to make
a replay cheaper, or the check will no longer cover what the command decided on.

## 4. Uniqueness — the boundary you expect to be empty

```java
class EmailNotTakenDecisionModel implements DecisionModel<CrmEvent> {
    private final EmailAddress email;
    private boolean taken = false;

    public EventFilter eventFilter ( ) {
        return EventFilter.forTypes(CustomerRegistered.class).tagged("email", email.value());
    }
    public void when ( Event<CrmEvent> e ) { taken = true; }
    public boolean taken ( ) { return taken; }
}

// in RegisterCustomerCommand.execute:
var claim = new EmailNotTakenDecisionModel(email);
var result = context.decisionModels(claim);
BusinessException.when(claim.taken(), "email already registered: " + email.value());
result.raiseEvent(new CustomerRegistered(customerId, email), Tags.of("email", email.value()));
```

"No two customers with this email" is a rule about a *set*, not an entity, and the reflex is to check
a read model — which is a race (see Shapes to avoid). The event-sourced answer is a consistency
boundary you expect to be empty: a decision model whose query matches the claim, reading **nothing**.
An empty read is still a boundary — the framework pins the stream's head before the read and presents
it as the expected reference (an absent head, on an empty stream, stays absent), and the append is
admitted only if *still* nothing matches. Two concurrent registrations of the same email:
exactly one wins, the other gets `OptimisticLockingException`, guaranteed per storage backend by the
eventstore TCK's `ConcurrentOptimisticLockingTest`. The `taken()` check in the command gives the
ordinary sequential case its `BusinessException`; the boundary is what makes the concurrent case safe.

Two things make the tag reliable as the uniqueness key. Matching is **exact** — no prefix, no
wildcard, no case folding — so the value must be normalised to one spelling before it becomes a tag,
which is step 1's job (`EmailAddress.of` lowercases and strips; `Tag` rejects padded whitespace rather
than fixing it). And the claim must be *on the event and in the query*: an event raised without the
tag is invisible to the boundary that is supposed to defend it.

*Costs:* the claim events must exist forever (releasing a claim is another event the model folds), and
the boundary serialises concurrent appends for one email — which is exactly what you asked for.

## 5. The edges — accept what arrived, validate what you do about it

Everything above runs inside a command, before the append. At the edges of the context the posture
inverts: **what has arrived can only be accepted; what you do about it is where the validation goes.**

- **A translator must not throw.** Translators run behind a projector, and a projector retries a failure
  with backoff and holds everything behind it: one inbound event that keeps throwing stalls that
  translator, every inbound event behind the bad one waiting, reported as `TranslatorFailed` each round. An inbound event that fails
  validation is *decided about in-band*: ignore it (the `default -> { }` arm), or record the rejection
  as a domain event, which makes the dead-letter view an ordinary read model. (Through the synchronous
  `boundedContext.inbound().translate(...)` an exception propagates to the caller instead — that path may
  validate loudly, because there is a caller to reject.)
- **An automation validates the outcome of its effect through `onFailure`.** The external call it
  makes can fail in ways only the automation can classify, and `AutomationFailureAction` is that
  classification: retry in place, let independent work overtake, or stop for a human.
  `ExecutePaymentAutomation` in the payments example is the reference — each failure mapped to an
  action *and* an event, dead letters and retry-with-delay both being events the todo list projects.
- **A policy validates nothing, and says up front what its command's "no" means.** It maps a domain event
  onto the command to issue; the command validates, as it would for a user. Whether a rejection of that
  command is an *answer* (record it and move on: `skipRejections()`) or a sign that something is wrong
  (hold everything behind it until someone looks: `stallOnRejection()`) is decided when the policy is
  registered — there is no default, because only the domain knows which it is.
- **Duplicate submission is an idempotency key, not a check.** "This request was already processed"
  cannot be validated by reading first — the duplicate can land between the read and the append. Give
  the raised event a key derived from the request (never from the attempt) and the storage silently
  ignores the repeat; an empty result means the work was already done, which for an at-least-once
  caller is success. Outbound events need no key of yours: a publisher's are keyed by the domain event
  they are published for, so a redelivered event publishes nothing twice.
- **A publisher validates nothing.** It maps a fact a command already decided on into the published
  language; anything that needs deciding — whether to publish at all, what to publish — is a command's
  decision, recorded as a domain event the publisher then maps.

## 6. Evolving a rule without breaking history

A new or tightened rule changes what may be *written from now on*; the events already stored were
valid under the rules of their day and stay readable under yours. Concretely:

- The rule lands in the factory (step 1) and the command (steps 2–4). Never in the canonical
  constructor of a persisted record, and never in an upcaster — an `Upcaster` runs on the read path, and
  an upcaster that throws on legacy data manufactures the same poison event a throwing constructor
  does (`SerdeFailureTest` pins what that looks like).
- Where old data must be brought up to the new shape, an upcaster *converts* — defaults a missing
  field, maps a retired value — it does not *judge*.
- If existing events genuinely violate a new invariant, that is a domain fact, not a serde problem:
  record a correcting event, or have the decision model treat the legacy state explicitly. The store
  offers no way to reject history retroactively, on purpose.

---

## Shapes to avoid

**A throwing compact constructor on a record an event carries.** Nothing fails at the time; the rule
waits in ambush for the first read of an event written before it. See step 1 for where the same rule
goes safely.

**Deciding on a read model.** `context.read(...)` is explicitly outside the consistency boundary — a
"check first, then execute" against a read model is a race, and the append succeeds against history
the check never saw. [CHOOSING-A-READ-MODEL.md](CHOOSING-A-READ-MODEL.md) opens with this rule (its
step 0); anything a raised event depends on belongs in a `DecisionModel`.

**Validating in a projection's `when()` — a read model's or a translator's.** The read path again,
with the same economics as the constructor case plus a worse blast radius. A projector retries a
failing run with backoff, but a rule fails the same way on every attempt, so the retries never get past
the event: the whole read model or translator stalls on it, everything behind it waits, and a
`ReadModelProjectorFailed` (or `TranslatorFailed`) is reported every round until the code is changed and
deployed. A projection that meets an event it considers impossible should record or skip it, not throw
at it.

**A uniqueness check without the boundary.** `claim.taken()` alone is the read-model race in decision
model clothing — correct in every test, wrong under concurrency. The empty boundary (step 4) is what
holds; the sequential check on top of it is just the better error message.

**An unkeyed effect on an at-least-once path.** An automation retries whatever did not complete; a
command it executes without a key derived from the todo item records the same fact twice on exactly the
retries the design promises will happen.

**Rules in an upcaster.** Converting is its job; judging is a poison-event factory. See step 6.

---

## Quick reference

| | runs | guards against | surfaces as | retry? |
|---|---|---|---|---|
| Value object factory | at construction | data that cannot be said | exception at the edge | no — fix the input |
| Input check (command) | before any read | a malformed request | `IllegalArgumentException` | no |
| Decision model check | after projecting history | a rule history rejects | `BusinessException` + `CommandRejected` | no — the answer is no |
| Business rule with an enforcement level | judged after the command ran | a rule people may break under conditions | `RuleViolationException` (a `BusinessException`) unless overridden, or recorded on the events — see [BUSINESS-RULES.md](BUSINESS-RULES.md) | no — override, or change the request |
| DCB append check | inside the append | facts newer than the decision | `OptimisticLockingException` | yes — re-execute (`Execution.retrying()`, bounded attempts) |
| Empty boundary (uniqueness) | inside the append | a concurrent duplicate claim | `OptimisticLockingException` | re-execute; then rejected by the check — under `Execution.retrying()` the re-decide's `BusinessException` propagates as the outcome |
| Tag requirement (`Tagged.tagRequirements()`) | where the command raises the event, and again on append | an event missing a tag its consistency boundaries select it by, or carrying one too many | `IllegalArgumentException`, nothing stored | no — pass the tag |
| Idempotency key | inside the append | the same request twice | empty result, silently | no — already done |
| Automation `onFailure` | after an effect failed | a failing external effect | `AutomationFailureAction` + an event | per the action |

**Testing the rules:** `CommandTest` speaks this page's language —
`given(events).when(command).then().businessError("Insufficient balance")` for steps 3 and 4, which
asserts the rejection is a `BusinessException` as well as its reason, so a rule thrown as an
`IllegalStateException` — what a bug throws — fails the test instead of passing it. A step 2 check in
the constructor throws before the harness is involved, so it is a plain `assertThrows(
IllegalArgumentException.class, ...)` around the constructor; one at the top of `execute` is
`.error(IllegalArgumentException.class, "...")`. `.error("...")` compares the root cause's message
alone, whatever its type, and is for the cases where the type is not the point. `.event(expected, tags)` to pin
that the claim tag really is on the raised event, and `.noEvents()` to prove a rejection stored
nothing. For business rules with an enforcement level, `as(actor)`, `whenEvaluated(...)` and
`then().rulesViolated()` assert what the kernel made of them (BUSINESS-RULES.md, section 11). The concurrent half of step 4 is the storage's promise, pinned per backend by the eventstore
TCK — your test asserts the sequential rejection and the tags, and leaves the race to
`ConcurrentOptimisticLockingTest`.
