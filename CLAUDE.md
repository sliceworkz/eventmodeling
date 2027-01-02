# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

This is a Java-based Event Modeling framework implementing event-sourcing patterns with a focus on vertical slice architecture. The project is organized as a Maven multi-module build. It is built on JDK 21 (CI and releases) and compiled with `--release 21`, so a consumer runs it on Java 21 or later; keep `maven.compiler.release` at 21 and use no API newer than 21.

**Core Modules:**
- `sliceworkz-eventmodeling-api`: Public API defining interfaces and abstractions
- `sliceworkz-eventmodeling-impl`: Framework implementation using ServiceLoader pattern
- `sliceworkz-eventmodeling-testing`: Base classes and utilities for testing
- `sliceworkz-eventmodeling-tests`: Integration tests, run against every event storage backend (in-memory, in-memory-fs, PostgreSQL 17/18)
- `sliceworkz-eventmodeling-examples`: Example applications (banking domain)
- `sliceworkz-eventmodeling-bom`: Bill of Materials for dependency management
- `sliceworkz-eventmodeling-parent-pom`: Parent POM with shared configuration

**External Dependencies:**
- Uses `org.sliceworkz:sliceworkz-eventstore` library (version in `sliceworkz.eventstore.version`, root pom) for event storage abstraction
- EventStore provides PostgreSQL, in-memory and file-backed in-memory implementations
- `sliceworkz-eventstore-testing` supplies the backend harness this project's tests run on (see Testing Approach)

## Build Commands

**Build entire project:**
```bash
mvn clean install
```

**Build specific module:**
```bash
cd sliceworkz-eventmodeling-api
mvn clean install
```

**Run all tests:**
```bash
mvn test
```

**Skip tests during build:**
```bash
mvn clean install -DskipTests
```

**Run specific test class:**
```bash
mvn test -Dtest=BankingExampleTest
```

**Check for dependency updates:**
```bash
mvn versions:display-dependency-updates
mvn versions:display-plugin-updates
```

**Verify license headers:**
```bash
mvn license:check
```

## Running Example Applications

**Banking Example (main method):**
```bash
cd sliceworkz-eventmodeling-examples
mvn compile exec:java -Dexec.mainClass="org.sliceworkz.eventmodeling.examples.banking.BankingExample"
```

The example demonstrates:
- Creating a bounded context with in-memory event storage
- Executing commands (OpenAccountCommand), and a `CommandWithResult` (OpenAccountWithResultCommand) for
  when the caller needs what the command decided
- Querying read models (AccountDetailsReadModel, AccountOverviewReadModel), and telling from
  `published()` whether an eventually consistent read already includes the caller's own write
- Narrowing the context to the application's surface (`BankingApi`) — and that application code never
  opens the event stream itself

**Closing The Books Example — bounded periods, and a read that is current without replaying (main method):**
```bash
cd sliceworkz-eventmodeling-examples
mvn compile exec:java -Dexec.mainClass="org.sliceworkz.eventmodeling.examples.banking.BankingClosingTheBooksExample"
```

Two ways of keeping a read cheap on a long history, side by side. The domain one is "closing the books":
`MonthClosed` summarises a period and `MonthOpened` carries the balance forward, so `MonthStatementReadModel`
replays one month rather than one account's lifetime. The framework one is step 3b — `CurrentBalanceReadModel`,
the file to read when a live model is impractical but an eventually consistent read is not current enough to
decide on. It seeds from `AccountBalancesReadModel` (a `PublishingReadModel` projected in the background) and
projects only what has not reached it, usually nothing. Step 11 adds the third reader,
`CachedBalanceReadModel` — a `CachingReadModel` holding only the accounts being read, tested with the
published `CachingReadModelTest` in `CachedBalanceReadModelTest`. Note that all of them share one `BalanceFold`: the base and
the delta are folded by different code paths, and the moment they disagree the answer starts depending on how
far the projector got.

**Payments Example — an automation whose work can fail (main method):**
```bash
cd sliceworkz-eventmodeling-examples
mvn compile exec:java -Dexec.mainClass="org.sliceworkz.eventmodeling.examples.payments.PaymentsExample"
```

The reference to copy when writing an automation that talks to anything outside its own context.
`ExecutePaymentAutomation` is the file to read: its `onFailure` maps each way a payment gateway can fail
onto an `AutomationFailureAction` *and* onto an event, with the reasoning for each pairing written down
next to it. The example runs all four paths — a payment that works, one rejected outright into the
dead-letter read model, one declined twice and deferred while the payments behind it proceed, and the
gateway going down entirely so the automation backs off and then catches up by itself. Note the two
distinct delays it shows, which are easy to conflate: `PaymentAttemptFailed.nextAttemptDueAt` defers **one
item** and is durable because it is an event, while `delayBeforeNextBatch` paces **the whole automation**
and deliberately is not.

`ExecutePaymentFeatureSlice` is also the reference for a slice that needs something from outside the
context. The gateway is a port: the application binds an adapter on the builder,
`.adapter(gateway).forPort(PaymentGateway.class)`, and the slice takes it with
`builder.port(PaymentGateway.class)` from `configureAutomation`, wiring its own todo list and
automation around it. `PaymentsExample` binds it `.monitored(...)`, declaring the decline and the rejection
business exceptions: every gateway call is then reported as `PortCalled`, `PortCallRejected` or
`PortCallFailed`, and `PaymentGatewayUnavailableException` extends `PortUnavailableException`, so an outage
is always a failure (see "Ports and adapters — monitored calls"). The slice keeps its wiring, the application keeps the choice of infrastructure,
and a deployed slice whose port has no adapter fails at `build()` naming the port. The alternative —
the application constructing the automation and registering it beside the scanned slices — loses
because the slice then carries metadata only, and every deployment repeats the wiring by hand.

The same four paths are covered deterministically — no polling, no sleeps — by
`ExecutePaymentAutomationTest` and `PaymentsToExecuteTodoListTest` in this module's `src/test`, built on
the published `AutomationTest` base. Those two files are the reference for how to *test* an automation,
the way `ExecutePaymentAutomation` is the reference for how to write one.

**Business Rules Example — SBVR enforcement levels, overrides and previews (main method):**
```bash
cd sliceworkz-eventmodeling-examples
mvn compile exec:java -Dexec.mainClass="org.sliceworkz.eventmodeling.examples.banking.BankingBusinessRulesExample"
```

The reference for business rules people may break under conditions. The banking rulebook in
`BankingDomainWithClosingTheBooks` uses every enforcement level: `WithdrawCommand` checks a strictly
enforced maximum, a pre-authorized overdraft (granted by the command itself to identified tellers, three
a day, on `OverdraftExceptionsTodayDecisionModel`), a post-justified large withdrawal and a guideline;
`DepositCommand` an override with explanation and a deferred enforcement. The two levels enforced after
the fact are followed up by ordinary slices fed by the rule tags: `justifywithdrawal` (a live read model
of what awaits justification, and the command that justifies it) and `excessbalance` (a todo list and an
automation). The example evaluates before it executes, the way a front end would, and prints each
judgement as the widget it becomes. `WithdrawCommandTest`, `DepositCommandTest`,
`JustifyWithdrawalCommandTest` and `ReportExcessBalanceAutomationTest` are the reference for testing it.

**Policy — whenever an account is frozen or closed, block its cards.** The same context carries the
reference policy: `blockcardsofaccount`'s `BlockCardsOfAccountPolicy` maps `AccountFrozen` and
`AccountClosed` (two variants of one fact) onto `BlockCardsOfAccountCommand`, which finds the cards still
usable on its own decision model and raises a `CardBlocked` per card — nothing when there is none, so a
redelivery or a second trigger blocks nothing twice. The slice registers it
`.fromNowOn().stallOnRejection()` and says why. `IssueCardCommand` decides on the account's standing, so a
card issued while the account is being frozen conflicts rather than slipping past the policy.
`BlockCardsOfAccountPolicyTest` (on the published `PolicyTest`) is the reference for testing a policy; the
`issuecard`, `freezeaccount` and `closeaccount` slices raise the facts it reacts to.

## Architecture Patterns

### BoundedContext Pattern

The framework uses a builder pattern to create bounded contexts:

```java
BoundedContext.newBuilder(MyContext.class)  // MyContext extends BoundedContext<D,I,O>
    .name("context-name")
    .eventStorage(eventStorage)
    .instance(instance)
    .features()                                   // feature-slice discovery is its own sub-builder
        .rootPackage(RootClass.class.getPackage())
        .done()
    .build()
```

Key concepts:
- **BoundedContext**: Main entry point providing `execute()` and `read()` capabilities. Context interfaces extend `BoundedContext<D,I,O>` directly (e.g., `Banking extends BoundedContext<BankingEvent, BankingInboundEvent, BankingOutboundEvent>`)
- **ServiceLoader pattern**: Implementation discovery uses Java ServiceLoader (see `BoundedContext.newBuilder()`).
  With no implementation on the classpath the lookup finds nothing, and `newBuilder` fails with an
  `IllegalStateException` naming the dependency to add and the service file it registers — the one
  failure every consumer who forgot `sliceworkz-eventmodeling-impl` hits, where a bare
  `NoSuchElementException` from `Optional.get()` names neither the framework nor the remedy.
  `BoundedContextNewBuilderTest` pins it, and it lives in the api module because that is the one place
  the implementation is by construction absent from the test classpath
- **Three event types**: Domain events (internal), Inbound events (received), Outbound events (published)
- **Instance**: Deployment/tenant identifier created via `InstanceFactory.determine()`

**`build()` assembles, `start()` runs — and the processor threads follow that split:**
- **The threads are created by `start()`, not by `build()`.** `ProcessorThreadManager` used to submit
  every processor from its constructor, and the module constructors run inside `build()`, so a context
  that was built and never started still had a thread per registered read model, automation, translator
  and dispatcher. Nothing was gained by it: a processor is constructed `STOPPED` and does no work until
  `start()` says so — `AutomationProcessor`'s constructor says as much, "don't run before start() or
  things might not have been initialized in the bounded context impl", which was a `volatile` flag
  holding live threads off a half-built context. Now the threads do not exist to be held off
- **An idle processor is free, and the lock its loop parks on is what makes it so.** Both processor
  loops, and the leader elector's heartbeat, park on `Parking` — a `ReentrantLock` with one `Condition`,
  in `module.threading` — and never in `Object.wait()` inside a `synchronized` block. On Java 21
  through 23 a monitor wait pins the carrier, so every parked virtual thread holds a platform thread,
  and the scheduler compensates only up to `jdk.virtualThreadScheduler.maxPoolSize` (256 by default):
  a deployment with more processors than that across its co-located contexts has processors that are
  never scheduled at all, with nothing failing to say so. A `Condition` parks through `LockSupport`,
  which unmounts the virtual thread. Measured on JDK 21: 64 virtual threads in a monitor wait grow a
  JVM from 8 to 74 platform threads; the same 64 parked on a `Condition` grow it by one. The
  alternatives — keeping the monitors and relying on JDK 24, where JEP 491 removes the pinning, or a
  platform thread per processor — are weighed on `Parking`; the library is built for release 21, and a
  virtual thread that costs nothing while parked leaves a platform thread nothing to buy. `Parking`
  keeps the monitor's semantics (a wake with nobody parked is lost, so every waker sets a flag the
  parker re-checks under the lock), with one deliberate difference: a zero timeout returns at once
  where `Object.wait(0)` waits forever. `ParkingTest` pins the thread count both ways, the second as
  the control that the measurement sees pinning at all; `IdleProcessorsHoldNoPlatformThreadsTest`
  pins it through a started bounded context full of idle read models and automations
- **What a background thread holds while it waits is a `ReentrantLock`, never a monitor**, for the same
  reason: the elector holds one over a round of lease requests, `AutomationLayoutWatch` while it reads the
  leases, `CachedReadModelReporter` while its listener writes. In a monitor the thread keeps its carrier,
  and on one processor whatever it waits for cannot run: an election round stopped every virtual thread for
  its whole budget, half of every heartbeat. A monitor stays fine around a few fields.
  `BackgroundThreadsKeepNoCarrierTest` and `AutomationLayoutWatchTest` pin it by recording pinned threads
- **The processors are started before their threads are submitted**, which is load bearing rather than
  incidental. `Processor.start()` signals a thread that may not be parked yet, and the stopped branch of
  each loop re-checks only its terminating flag before waiting — so a signal arriving first is lost and
  the processor sits out a full poll interval (10s, or 30s while stopped) before noticing it was started.
  Starting first means the loop's very first pass reads a processor that is already running. The threads
  are submitted once, so the `stop()` → `start()` restart path still just signals the parked ones
- **The slices' `start...` methods run at the first start only** (`BoundedContextImpl.slicesWired`). Nothing
  undoes what they wire — routes, schedulers, bus subscriptions — so it all outlives a `stop()`, and a restart
  that ran them again would register it twice: a web server refuses the duplicate route, which fails the start
  and leaves the context `STARTING`, and a scheduler or a subscription silently runs double. The alternative —
  a `stop...` counterpart per aspect — loses because a web server cannot take a route back while it serves. A
  first start whose wiring threw leaves the flag unset, so the next one fails as loudly rather than running a
  context half wired. The elector's thread likewise waits for the next `start()` while its context is stopped,
  instead of for a heartbeat after a last round that no longer moves, which is a busy loop per stopped context.
  `BoundedContextLifecycleTest` and `StoppedElectorIsIdleTest` pin both
- **A build that fails releases what it had made.** `build()` hands the caller nothing when it throws —
  no context, so no `terminate()` and no shutdown hook — so anything constructed by then is unreachable.
  This is an ordinary path, not a corner: all four registries reject a duplicate or anonymous component
  name from the middle of the sequence, and the modules built before the rejection have already
  subscribed their processors to their streams, which the event store holds until it is closed. `build()`
  now terminates the modules it got through and closes the store it opened, in reverse order, with any
  cleanup failure attached to the build failure as a **suppressed** exception rather than replacing it.
  The storage is untouched, as everywhere else — it came from outside
- **`build()` still does event-store I/O**, and this change does not address that: a `ProjectorProcessor`
  drops the stale bookmark of an `EPHEMERAL` read model and reads a durable one's own bookmark from its
  constructor, so building a context costs a round trip or two per read model before anyone asked it to
  run. Making `build()` genuinely side-effect-free means moving that (and the `subscribe`) into the
  processor's own thread, which is a larger change
- `ProcessorThreadManagerTest` pins the timing, the start-before-submit order, the single submission
  across a restart, and that terminating a never-started manager neither throws nor leaves a later
  `start()` able to put terminated processors back on threads. `FailedBuildReleasesWhatItBuiltTest` pins
  the cleanup, by counting what the failed build subscribed to the storage against what it gave back

### The capability surface is filed by audience, and a caller holds its own

**A built context can do everything, and almost no caller needs all of it.** `BoundedContext<D,I,O>`
extends `AllCapabilities<D,I,O>`, so one reference executes commands, reads read models, appends a
domain event no command raised, translates inbound events, stops an automation, restarts a
projector, erases a person, hands out a port and terminates itself. A web controller handed `Banking`
— which is what it gets unless the wiring says otherwise — can call `erase()`, `stopAutomation()`
and `event()`, and nothing at compile time objects. [WHO-MAY-DO-WHAT.md](WHO-MAY-DO-WHAT.md) is the
user-facing version of this section; keep the two in step via the link rather than restating one in
the other, and when advising on who holds what, name the audience.

- **`AllCapabilities` is a composition of audiences and declares nothing itself.** Interfaces
  narrower than the context, each the surface of one caller: `ApplicationCapabilities<D>`
  (`execute`, `evaluate`, `read`, `aggregate`) for code driving the domain,
  `OperationsCapabilities` (the two admin capabilities and health) for an operator's tooling,
  `PrivacyCapability` for an erasure request, `ProvidedEventCapability<D>` for the escape hatch, and
  the owner's own — `LifecycleCapability`, `PortsCapability`, `FeatureSliceCapabilities` — which stay
  leaves on `AllCapabilities` because only whatever called `build()` has a use for them. The inbound
  and outbound streams are reached through `InboundStreamCapability<I>.inbound()` and
  `OutboundStreamCapability<O>.outbound()`, whose results the owner narrows for their audiences — the
  inbound edge (`TranslationCapability<I>`) and a reader of what came in or went out
  (`ReadModelCapability<I>` / `<O>`); see "The inbound and outbound streams" below
- **Narrowing costs a reference type and nothing else.** A built context already *is* each audience,
  so `ApplicationCapabilities<BankingDomainEvent> app = banking;` is the whole
  technique: no wrapper, no conversion, no builder setting. Build the context in one place and hand
  out the narrow types from there. An alias interface beside the context interface —
  `interface BankingApi extends ApplicationCapabilities<...>`, with `Banking extends
  BoundedContext<...>, BankingApi` — drops the type arguments from every call site for the same
  reason `Banking` exists at all; the two paths to `ApplicationCapabilities` must agree on their
  arguments, which makes a mistyped alias a compile error rather than a second surface
- **It is a boundary of discipline, not of security**, and the docs say so: the object behind a
  narrowed reference is still the whole context and a cast reaches it. The reference type is the
  boundary Java offers everywhere else, and reaching past it has to be written down, so it shows up
  in review
- **`event()` is deliberately off the application surface.** It appends a domain event with no
  decision model read and no boundary checked, so no `OptimisticLockingException` is possible — for
  facts already settled before they reach the context (a CRUD front-end, an import, a migration), and
  for automations and translators through their own context. Left on the application surface it is
  the one capability whose misuse is silent: the append succeeds, and the invariant the command path
  would have checked is simply never checked. Opting into it by naming `ProvidedEventCapability` is
  what makes reaching for it visible
- **`aggregate` rides with `execute`, `incoming` does not.** Both write paths on
  `ApplicationCapabilities` go through a boundary — a command pins one at the stream head, an
  `Aggregate` raises within its identity — where `event()` goes through none; a team using one of the
  two write styles never registers the other, so bundling costs it nothing. `incoming`/`translate`
  stay separate — on `inbound()` — because feeding the domain external events is a different job from
  deciding on a user's behalf, and an adapter doing both holds both types
- **The groupings are by audience, never by style.** The alternative — a `CQRSCapabilities` and a
  `DCBCapabilities` naming the two ways to drive this framework — loses because a style is not a
  caller: both would carry `read`, both would need `LifecycleCapability` to be usable as the one type
  a CQRS-style or DCB-style application holds, and the result is that the nearest thing to an
  application surface hands out `terminate()` while no declarable type means "execute commands and
  read read models". Which write path a team uses is a property of what it registers, not of who
  holds the reference
- **A capability added later has to be filed.** `CapabilitySurfaceTest` fails a method reachable on a
  bounded context and on no narrower reference — including one declared straight on `AllCapabilities`
  — and pins the direct superinterfaces of `AllCapabilities`, `ApplicationCapabilities` and
  `OperationsCapabilities`. This is the half no compile probe reaches, and it is silent otherwise: a
  capability that widens only the wide surface breaks no test, because the extra method is never
  called through a narrow type. `CapabilityAudienceTest` pins the other half by running javac against
  probes — each audience accepts its own methods and refuses the others', a built context still
  carries everything, it narrows to every audience without a cast, and the alias-interface
  declaration compiles while one contradicting the context's own event types does not

### The inbound and outbound streams: `inbound()` and `outbound()`

**Whatever is about one of the context's two edge streams is reached through `inbound()` or
`outbound()`, on the builder and on the context; the root of either is the domain stream and the context
as a whole.** On the builder, `inbound()` (`InboundSpecification`) takes the translators, the read models
over the inbound stream and the inbound legacy event types; `outbound()` (`OutboundSpecification`) the
publishers, the dispatchers, the read models over the outbound stream and the outbound legacy event
types; each returns to the builder with `done()`, and a read model registration ends on the builder, as
on the root. On the context, `inbound()` hands out `InboundCapabilities<I>` (`incoming`, `translate`,
`read`) and `outbound()` `OutboundCapabilities<O>` (`read`). The domain legacy event types are
`legacyEventTypes(...)` on the root.

- **A read model may be projected from the inbound or the outbound stream.** It is the same
  `ReadModel<E>`, declared over that stream's event type — so `PublishingReadModel`,
  `SqlReadModelProjector`, `SeededReadModel`, snapshots and the live/eventually-consistent choice all
  carry over — registered on `builder.inbound()`/`outbound()` and read through
  `context.inbound().read(...)`/`outbound().read(...)`. What came in (whether a translator claimed it or
  not) or went out, counted per type or per tag value. `ReadModelModule` is built once per stream
  (`ProjectedStream`), each over its own stream, with everything the domain one has: the startup wait
  for in-memory read models, the processor admin, leader election for a `SHARED` one, the health check
- **Its bookmark is keyed under a processor type of its own** — `inbound-readmodel`,
  `outbound-readmodel` — so a read model over the inbound stream may share a name with one over the
  domain stream, and the domain one keeps `readmodel`, which every bookmark placed before is named
  under: no bookmark moves. The alternative — one `readmodel` type for all three — loses because two
  read models of one name on two streams would share a bookmark, each skipping what the other read,
  with nothing raised. For the same reason an operator addresses them as
  `ProcessorKind.INBOUND_READ_MODEL`/`OUTBOUND_READ_MODEL` (names are unique per kind), health reports
  them as `inboundReadModels`/`outboundReadModels` with their lag measured on their own stream, and
  the read model lifecycle events (`ReadModelProjectorStarted`/`Failed`/`Stopped`,
  `EventuallyConsistentReadModelUpdated`, `LiveModelProjected`) and the slice member carry `stream` —
  `inbound` or `outbound`, `null` for the domain stream and on an event stored before it existed
- **`build()` holds each registration to its stream's event type**: a read model on
  `builder.inbound()` is checked against the inbound root by
  `rejectComponentsOfAnotherContextsEventTypes`, a domain read model there is refused naming the
  stream. And a read through the wrong stream does not compile: `read` is
  `<R extends ReadModel<? extends E>>` on a `ReadModelCapability<E>`, and the root's `E` is the
  domain type
- **One read model type and one capability type, used three times.** Java has no union bound
  (`<R extends ReadModel<? extends D | I>>` does not parse), overloads of `read` by bound erase to the
  same signature, and a class cannot implement `ReadModelCapability<D>` and `<I>` both — so the context
  is a `ReadModelCapability<D>` and hands out the other two. The alternatives — an `InboundReadModel`
  and `OutboundReadModel` interface beside `ReadModel` — lose because every read model base class
  would need a twin per stream
- **It reads and decides nothing.** Not a decision input (a command's boundary covers the domain
  stream alone, and `CommandContext.read` is typed by the domain event type), not a todo list (an
  automation waits on its todo list's bookmark under the `readmodel` type —
  `rejectAutomationsWhoseTodoListIsNotProjectedHere` only counts domain registrations), not a
  publisher's read (`rejectPublishersWhoseReadModelsAreNotLiveHere` likewise), and no
  `readUnbounded`
- **`inbound()` serves two audiences with one object**, since a context can be a
  `ReadModelCapability` of one event type only: the edge feeding the domain and a reader of what came
  in. The owner narrows it — `TranslationCapability<I> edge = banking.inbound();`,
  `ReadModelCapability<I> screen = banking.inbound();` — exactly as it narrows the context itself.
  `outbound()` only reads: nothing but a publisher writes the outbound stream
- **The publisher sits on `outbound()` although it reads domain events**: it is the only writer of the
  outbound stream, so everything the context tells the world is registered in one place. It keeps its
  rule of being registered from `configureAutomation`
- **`legacyEventTypes(...)` per stream**, rather than one positional `(domain, inbound, outbound)`
  triple of `Class<?>` where swapping two still compiles, and in the eventstore's word for it
- `InboundAndOutboundReadModelTest` pins the projection of both streams, eventually consistent and
  live, a shared name across streams, the processor kind, the stream on the lifecycle events, the
  build-time type check and the todo-list refusal; `ForeignEventTypeRegistrationTest` the type check
  per stream; `CapabilitySurfaceTest`/`CapabilityAudienceTest` the surface (the two audiences of
  `inbound()`, reads refused through the wrong stream, `incoming` gone from the root);
  `InboundLiveModelTestRunsOnEveryBackendTest`/`Outbound...` the published test bases. The banking
  `inboundtraffic` slice and `InboundTrafficReadModelTest` are the worked example

### Feature Slice Pattern

Features are organized as vertical slices:

1. **@FeatureSlice annotation**: Classes annotated with `@FeatureSlice` are discovered via package scanning. It carries only what the code cannot say — its `chapter`; see "A slice's annotation carries what the code cannot say" below
2. **Slice interface**: Feature slices implement `Slice<C>` where `C` is the bounded context type (e.g., `Slice<Banking>`). That declaration is what decides which context deploys the slice when several share a root package — see "A feature slice is scanned for the bounded context it declares" below
3. **Types of feature slices** (`SliceType`, derived from what the slice registers, never declared):
   - `STATE_CHANGE`: a command (or aggregate) raising domain events
   - `STATE_VIEW`: read models and nothing else
   - `AUTOMATION`: an automation and its todo list — or any command beside a read model — or a policy
   - `TRANSLATION`: a translator
   - `UNCLEAR`: parts fitting no pattern, or several
   - `UNDEFINED`: nothing registered

**Feature Slice Structure:**
```
features/
  openaccount/
    OpenAccountFeatureSlice.java      # Configuration class with @FeatureSlice
    OpenAccountCommand.java            # Command implementation
  accountdetails/
    AccountDetailsFeatureSlice.java
    AccountDetailsReadModel.java       # ReadModel implementation
  accountoverview/
    AccountOverviewFeatureSlice.java
    AccountOverviewReadModel.java
```

### Entities and typed ids

**An `Entity` is a kind of thing with identity that events are about — account, customer, payment,
month — and it is what a tag key names.** Declared once per kind, next to the record that identifies
one instance of it, in the domain interface:

```java
public interface BankingDomain {
    record AccountId  ( String value ) implements EntityId { }
    record CustomerId ( String value ) implements EntityId { }

    Entity<AccountId>  ACCOUNT  = Entity.of("account",  AccountId::new);
    Entity<CustomerId> CUSTOMER = Entity.of("customer", CustomerId::new);
}

AccountId accountId = ACCOUNT.newId();                                  // mint
result.raiseEvent(new AccountOpened(accountId, customerId, LocalDate.now()),
        ACCOUNT.tag(accountId), CUSTOMER.tag(customerId));              // tag
EventFilter.forTags(ACCOUNT.tag(accountId));                            // query
ACCOUNT.idIn(event.tags());                                             // read back, Optional<AccountId>
ACCOUNT.idsIn(transfer.tags());                                         // an event about two accounts, Set<AccountId>
```

- **The id type is part of the entity, and that is what the one-line record per entity buys.**
  `AccountOpened(AccountId, CustomerId)` cannot be built with its arguments swapped, a read model
  asking for a `CustomerId` cannot be handed an account, and `ACCOUNT.tag(customerId)` does not
  compile. The alternative — one shared id type for every entity, `AccountOpened(Id accountId,
  Id customerId)` — loses because every one of those compiles, and the mistake surfaces as a query
  that finds nothing or a tag on the wrong entity, never as an error. Every call site names the
  entity anyway (`accountId`, `customerId`); the record makes the compiler see what the name says
- **An event is about as many instances of an entity as it is tagged with, and the two reads say
  which shape they answer.** `idIn(tags)` answers an event about *one* instance and throws
  `IllegalStateException` for one tagged with several — a transfer carrying `account:from` and
  `account:to` has no single account to answer with, and the eventstore's `Tags.tag(key)` refuses
  to pick whichever hash order put first; `idsIn(tags)` is the read for that shape, built on
  `Tags.tags(key)`. A todo list or read model over events that can carry two ids of one entity
  reads them with `idsIn`
- **The record stays a plain carrier; the entity is the factory.** `Entity.id(String)` strips and
  rejects a blank value, `Entity.newId()` mints a UUID. Validation deliberately does not live in the
  record's constructor: an id is carried inside event payloads, and Jackson reconstructs a payload
  record through its canonical constructor on every read of history, so a constructor that throws
  turns a tightened rule into a poison event (the value-object rule in WHERE-VALIDATIONS-GO.md)
- **Two things are wire format.** The entity *name* is the tag key on every event tagged with it,
  and the id record's component must be called `value`: an id is stored as `{"value":"..."}` inside
  the payload. Renaming either changes what new events carry and none of the old ones. The record's
  *class* name is not stored — the serde uses no default typing — so the record can be renamed or
  moved freely
- **Tags are made through the entity, never through a static factory beside it.** `tag(id)` and the
  bare `tag()` flag are instance methods, so the id type is checked and the key cannot be misspelled.
  The entity makes a `Tag` and nothing else: everything that takes tags takes `Tag...` too
  (`EventFilter.forTags`, `.tagged`, `CommandResult.raiseEvent(event, Tag...)`), and `Tags.of(...)`
  is for the few places that take a `Tags` alone. The alternative — a `tags(id)` beside `tag(id)`
  answering the same tag as a `Tags` — loses because it is a second spelling of one call, and the
  one people reach for first wraps a single tag where nothing needs it wrapped. Static `Tag`/`Tags` factory classes taking an entity and an id — the
  natural alternative — lose because they would duplicate these methods under a second name and
  cannot be typed by the entity they are handed. A tag whose value is not the identity of anything
  (a region, a channel) is an ordinary `Tag.of("region", "EU")`; not every tag is an entity
- **An event states its own tags: the domain's sealed root extends the eventstore's `Tagged`**, and
  each event answers `eventTags()` through its entities — `Tags.of(ACCOUNT.tag(accountId),
  MONTH.tag(monthId(month)))` — so a command raises it with only the tags its payload does not carry
  (`result.raiseEvent(event)`, or `raiseEvent(event, Tag.of("channel", "atm"))`). The store merges the
  two (a union: the kernel's `x-*` tags are kept), and checks the event's `tagRequirements()` (an
  eventstore `TagRequirement` per key: one or more, `exactlyOne()`, `exactly(n)`, `between`,
  `atMostOne()`) for every append. `CommandResultImpl.raiseEvent` runs the same check
  (`TaggedEvents.checkRaised`), so a tag the command forgot fails where it raised the event; the
  store's check is the one that decides, and covers aggregates, `event(...)`, translators and seeded
  test history alike — which is why a test's `given()` events need no tags the event states. `TRANSFER.tag(transferId)` stays the one
  spelling: the alternative — `transferId.tag()` on the id record — loses because it is a second
  spelling of one call, and a registry from id class to entity would depend on class-initialisation
  order. **An event about two of one entity carries the entity's key twice** (`account:A`,
  `account:B`, read back with `idsIn`); a role is a key of its own **beside** it, declared as an
  `Entity` of the same id type (`FROM_ACCOUNT = Entity.of("from-account", AccountId::new)`), never
  instead of it: a decision about everything that happened to an account reads `account`, one
  genuinely about the role reads `from-account` and is not conflicted by the other role. A count is of
  distinct tags, so a transfer to the same account carries one `account` tag and both role tags.
  Tags are stored with the event: changing `eventTags()` re-tags nothing already stored.
  `TaggedEventsTest` pins the raise-time check, the merge, the seeded history and the role boundary per
  backend; the eventstore's `docs/design/tagged-events.md` has the rejected alternatives
- **Two entities are equal when their names are equal**, whatever id type each was declared with:
  the name is what an event carries, the id type is a compile-time convenience of the declaring code.
  A name containing `':'` is rejected at declaration, since the eventstore's `Tag` rejects it as a key
- **Naming.** `Entity` rather than `Concept`: the id identifies an *instance* — one account — so a
  "concept id" would name the wrong level (the concept's identity is its name). `Entity` rather than
  `Aggregate`: an event can carry several entities' tags at once, which is the point of DCB and the
  opposite of an aggregate boundary. `Entity` rather than `TagKey`: the type exists to give the domain
  a vocabulary over the eventstore's tags, not to rename the mechanism
- **In tests**, `IGNORE_ID()` goes through the same factory — `PROJECT.id(IGNORE_ID())` against an
  actual built from `PROJECT.newId()` — so the marker sits on the record's nested `value` line, which
  is where `assertCompareObjects` looks for it (`IgnoreIdMarkerTest`)
- `EntityTest` in the api module pins the tag shape, normalisation, the rejections, `idIn`, equality
  on the name and the UUID minting; the examples' `BankingDomain`, `BankingDomainWithClosingTheBooks`
  (where a *month* is an entity, `MonthId`, with a `monthId(YearMonth)` helper so every tag spells it
  the same way) and `PaymentsDomain` are the shapes to copy

### Core Component Interfaces

**Commands:**
- Implement `Command<DOMAIN_EVENT_TYPE>`
- Return `CommandResult` containing raised events
- Access bounded context capabilities via constructor injection
- Unlike every other component, a command is not wired into the bounded context: it is instantiated by
  the caller, executed ad hoc, and attributed to its feature slice by package convention. A slice can
  still declare its commands from `configureCommand` with `builder.command(PlaceOrderCommand.class)`,
  which is purely declarative — it only adds them to the slice's `members` on `BoundedContextStarting`,
  so an observer (the dashboard) shows them from startup instead of after their first execution

**A command raises domain events, and a `Publisher` tells the world — there is one command shape:**
- `Command<D>` (and `CommandWithResult<D,R>`, for a caller that needs what it decided) decides on
  decision models projected from the domain stream and raises domain events, appended to that same
  stream in one append guarded by the boundary the models were read within. Nothing but a publisher
  writes the outbound stream
- **"Record the fact and publish it" is a command and a publisher.** The command records its
  conclusion as a domain event — a best practice anyway, since the conclusion is a fact of the domain —
  and a `Publisher` registered on the context maps that event into outbound events after it is stored.
  A dispatcher then sends them. Command → domain event → publisher → outbound event → dispatcher: every
  hop bookmarked and at-least-once, and every outbound event traces back to the domain event it was
  published for. A publication that needs a decision made later (waiting on other facts, on time, on an
  external answer) is a todo list and an automation executing a command, whose domain event the
  publisher then maps
- **Why not a command that raises both, or an outbound command.** The two streams commit independently
  (purposes `domain` and `outbound`), and the eventstore SPI appends to one stream per call, so a
  command raising into both could not be atomic. A command raising outbound events only — deciding on
  domain events, appending to the outbound stream — loses because its decision models cannot guard its
  append: the `AppendCriteria` they produce travel with an append against a stream where domain event
  types never occur, so the check matches nothing and admits everything, silently. It would also need
  a helper composing its append with a domain event in the one safe order, keys derived per stream,
  which is exactly the shape that is easy to hand-roll wrong. A publisher needs none of it: it decides
  nothing, and its keys come from the domain event, so there is nothing to order and nothing to
  forget. The cost is one bookmarked hop between the fact and its publication
- **A command that calls neither `decisionModels(...)` nor `noDecisionModels()` has decided on
  nothing.** Those two calls are the only way to obtain the `CommandResult` events are raised on, so
  silence can only mean nothing was raised; `DCBCommandContextImpl.getCommandResult()` then does what
  `noDecisionModels()` would — match-none, no head taken, nothing read, nothing appended — and the
  execution reports `CommandExecuted` with no events. The alternative — rejecting the silence with an
  `IllegalStateException` — loses because it fails an execution whose outcome is already fully
  determined (a command that reads, finds nothing to do and returns early), for a call that would
  change nothing about it. `CommandWithoutDecisionModelsTest` pins it
- **How an execution is keyed is one choice, made by the command: `CommandResult.idempotencyKey(key,
  CallerKey)` or `idempotencyKey(CallerKey)`.** `CallerKey` says how the caller's key relates to the
  command's own: `REQUIRED`, `REFUSED`, `PREFERRED` (the caller's wins, the command's is the fallback) or
  `IGNORED` (the command's wins); saying nothing leaves the caller's key, if any, as the key. A
  combination that makes no sense (`REQUIRED` beside a key of the command's own, `PREFERRED`/`IGNORED`
  without one) is an `IllegalArgumentException` where the command says it, and a caller breaking the
  command's choice an `IllegalStateException` before anything is appended. The alternative — a method per
  choice (`requireIdempotencyKey`, `fallbackIdempotencyKey`, `exclusiveIdempotencyKey`, …) — loses because
  five unrelated-looking features hid one question asked of one key. `CommandResultCallerKeyTest` pins the
  table
- **A command-level key on a command raising several events becomes a key per event.** The store
  holds a key per event, scoped to the stream, and refuses a batch repeating one — so
  `CommandResultImpl.applyIdempotencyKey` leaves a single event's key as it is (what every key on
  record was written under) and gives the events of a larger batch `<key>/1`, `<key>/2`, … in raise
  order, skipping events keyed by hand without shifting the others. That is the shape the eventstore
  prescribes (see "Idempotent appends" in its CLAUDE.md), and it buys its batch rule whole: a retry
  finds every derived key stored and is swallowed as `Optional.empty()`, and a batch mixing stored
  keys with new ones — a re-execution under the same key that raised a different set of events — is
  refused as `IdempotencyKeyConflictException` with nothing stored, rather than landing half a
  decision. Derivation by position is stable only for a command raising the same events in the same
  order each time; a command whose event count varies under one key keys its events itself, from what
  each is about. `DCBCommandIdempotencyTest` pins the derivation, the swallowed retry and the refusal

**A command's consistency boundary is pinned at the domain stream's head before its decision models
are read:**
- `DCBCommandContextImpl` takes `queryEventStream.head()` first, bounds every decision-model read at
  it (`EventQuery.notAfter`, `Projector.runUntil`), and presents it as the expected reference of the
  append. The lock filter is the union of every filter the models were read with — see the section
  below for what goes into it. A command with no decision models pins nothing: its filter is
  match-none, so the reference is moot
- **Why pin, and why first.** A command reads more than once whenever it has a savepoint model (one
  read per savepoint, then the forward reads), and nothing makes the group atomic. Pinned first and
  shared by every read, the boundary makes an event landing between two reads fall *after* the
  reference for all of them, so the check raises it; a reference taken from any one read belongs to
  that read alone and re-opens the window. The alternative — pin only when there are several reads,
  from the models' own newest event — loses on the one shape that has no such event to pin from, an
  empty boundary: the reference then falls back to whatever the last read saw, and an event matching
  an earlier model slips under it. `CommandBoundaryPinningTest.
  aConflictBetweenTwoReadsOnAnEmptyBoundaryIsCaught` is that case
- **The pin is a read bound, never a filter bound.** `notAfter` is technical — "read up to the moment
  the command decides" — and stays on the query; the filter keeps only what each model declared
  relevant, `until` and `after` included. That is what lets the filters go into the lock check as
  they are, below
- **An absent head stays an absent reference.** It means an empty stream, and under a real filter the
  check reads it as "I decided on an empty boundary" and rejects any matching event — which is the
  uniqueness pattern in WHERE-VALIDATIONS-GO.md, unchanged. A stream that holds *other* events pins
  at its head instead, and the boundary is "nothing matching up to the head and nothing after",
  which is the same claim with a cheaper cursor
- **What it costs, and what it buys.** One `head()` per command with decision models — three
  reference columns off the stream position index on Postgres, no payload — and every model read
  carries a `notAfter`. What it buys is the shape of the DCB check: on Postgres the probe walks every
  *stream* event after the reference, and the framework's stream is the whole bounded context, so a
  reference at a quiet entity's own newest event walked everything the context appended since it
  (~0.2 µs each: an entity idle for five million context events cost about a second per command, and
  again per retry). The head leaves the probe the handful of events appended during the command,
  whatever the entity. The eventstore's `decide-then-append-fresh` benchmark is this pattern
  measured: ~4 ms/op against ~450 for the unbounded decider on the large tier
- **The outcome of every append is unchanged.** A read bounded at the head has no matching event
  between the model's newest event and the head, so "nothing matching after the head" is the same
  verdict as "nothing matching after the newest event read". Only the reference value moves. The
  head need not match the lock filter — it is a cursor for the check, and only matching events after
  it count
- **`head()` is what makes this safe to do on every command.** It never deserializes, upcasts or
  decrypts, so a poison event at the stream head, a legacy event upcasting into nothing, or a sealed
  value under an unreachable key store cannot fail the command or read as an empty stream — the
  typed `backwards().limit(1)` idiom fails on all three. And the reference it returns names the
  stored event whole: the eventstore's `notAfter` bounds stored events, so a head that upcasts into
  several current events is read in full (the eventstore's `HeadTest` pins all of this per backend)
- `CommandBoundaryPinningTest` pins the framework half per backend: a matching event after the read
  conflicts whatever sits at the head and an unrelated one does not, an empty stream is an empty
  boundary, the criteria reference is the head rather than the model's newest event, every model
  read is bounded at it, one head lookup per command and none without decision models

**How a command reads its decision models: each savepoint on its own, the forward reads merged:**
- **A savepoint model's savepoint is read first, on its own** (its `initQuery`, bounded at the head),
  because what it finds decides where the model's forward read starts. A forward, unlimited
  `eventQuery` then becomes that model's filter narrowed with `afterIfLater(savepoint)` — an item
  bound, so it is a plain filter again and can share a physical read with others. A model whose
  `eventQuery` is backwards or limited keeps a read of its own, resumed after the savepoint as before
- **Reads are merged by `(direction, notAfter, bounded)`.** The models' filters are united with
  `EventFilter.or` — each item keeps its own bounds, so a model bounded after its savepoint and one
  bounded `until` a closed period share one read — and every event read is handed to each model whose
  filter matches it (`CompositeDecisionModel`). Bounded filters merge only with bounded ones and the
  plain models keep their read: on Postgres a filter whose items differ in their bounds runs as a
  union of per-item branches, which costs a plain model its single index walk. Measured
  (`SavepointReadsMeasurement`, three savepoint models and one plain one over 20.000 events): nine
  reads per command before, seven after; on PostgreSQL 18 26,6 ms per command, 30,1 ms merging every
  read into one, 25,7 ms with the bounded and plain reads apart. In memory the bounded read scans the
  log from its start, 6,0 against 7,1 ms
- **Each model is handed exactly what its own read would have returned**, savepoint first, then what
  followed it. `SavepointModelsShareOneReadTest` pins the read count, the per-model results, a model
  without a savepoint replaying its whole history in the merged read, and the conflicts below

**The lock filter is the union of *every* filter a decision model was read with — its `eventQuery`
and, for a savepoint model, its `initQuery` — with their item bounds as they are:**
- **The eventQueries are collected after the reads**, because a savepoint model only learns its query
  once its `initQuery` has run — the `Projector` calls `eventQuery()` after handing it those events —
  so a union taken up front would describe a query that was never executed. Where such a model starts
  out match-none, that union is match-none, which is precisely `AppendCriteria.none()`: the command
  would decide on facts it never locked and append with no consistency check at all
- **The initQueries are in it because a savepoint model decides on two reads and both are facts.**
  "The newest savepoint is X" is as load-bearing as "these are the movements after it": a command
  stamps what the savepoint told it — the active period, the carry-forward balance — into the events
  it raises. Locked on the `eventQuery` alone, an event of a savepoint type landing after the
  boundary matches nothing in the criteria, the append is admitted, and that stale answer is written
  *after* the event that changed it, with nothing raised. The hole is systematic rather than
  occasional: the savepoint pattern asks for the two queries to name **disjoint** event types, or the
  savepoint is double-processed — so the types most able to invalidate the decision are exactly the
  ones the `eventQuery` does not name. The alternative — leaving it to each model to widen its own
  `eventQuery` with the savepoint types — loses twice: it is silent when forgotten, which is the
  property that made this a hole in the first place, and it only holds for the canonical
  `backwards().limit(1)` savepoint, since a narrower init filter then really does double-process
- **Direction and limit play no part**, which is what lets a `backwards().limit(1)` query join the
  union at all: an `EventFilter` carries neither, and `EventFilter.or` is the union. The fact locked
  on is "no event of these types, for these tags, after the boundary", not "the newest one is still
  the newest" — the same fact, checked against the pinned head
- **It is locked whether or not the model found a savepoint.** A model that found none replayed from
  the beginning, and a savepoint appearing after the boundary makes that answer just as stale. The
  cost of being conservative here is a false conflict for a model whose `initQuery` seeds something
  the command does not decide on, which a retrying `Execution` clears; the cost of the other way round is
  silent. There is deliberately no `lockFilter()` override to opt out — it would be a second,
  greppable way to turn the check off, for a case nobody has hit
- **Item bounds go in as they are, and `AppendCriteria` prunes them against the head.** An item
  bounded `until` the head or earlier can match nothing appended later and is removed; an `after` at
  or before the head — a savepoint model's lower bound — is dropped, since every event after the head
  is after it too. So a model bounded on a closed period adds nothing to the check, and a savepoint
  model's forward filter locks what it names after the head. When every item is removed the append is
  unconditional, which is correct: the decision rests on history no later append can change
- **What it costs on Postgres** is one more OR-group per savepoint model in the DCB probe. The
  reference is the head, so the probe walks only what landed during the command — nothing like the
  or-groups cost the eventstore's notes measure on a stale cursor
- `CommandLockFilterTest` pins it per backend: a savepoint landing after the read conflicts, and does
  so for a model that found none, another entity's savepoint does not, the filter covers both queries
  with each keeping its own tags, and the criteria carry no bound once pruned against the head.
  `DCBDecisionModelTest`'s `optimisticLocking_*_conflictOnSavepointEventType` pair covers the same
  through the classic models

**`Execution` — how a command is executed, and the DCB retry loop, written once so it cannot be
hand-rolled wrong:**
- An `OptimisticLockingException` is the routine DCB outcome under contention, and the documented
  answer has always been "re-execute, which re-projects and re-decides" — so every caller wrote the
  same bounded loop, and the natural mistake (retrying with the stale decision instead of re-reading)
  is exactly the one DCB exists to prevent. `execute(command, Execution.retrying())` is that loop.
  What makes the retry correct is not the loop but the execution model it rides on: each attempt
  builds a fresh command context, so the decision models are re-projected and the command re-decides
  against the new facts
- **There are two `execute` forms per command shape: `execute(command)` and `execute(command,
  Execution)`.** An `Execution` (api, `commands`) is an idempotency key and a `RetryPolicy`, built with
  `Execution.retrying()`, `Execution.retrying(policy)`, `Execution.idempotent(key)` and the withers
  `withRetry(...)`/`withIdempotencyKey(...)`; `Execution.ONCE` is no key and one attempt, what
  `execute(command)` does. The alternative — an `executeWithRetry` beside `execute`, each overloaded per
  key — loses because it spread one choice over two method names and ten overloads, where a value says
  it once, the way an `EventQuery` says how a filter is read
- **The loop lives in the bounded context** (`RetryOnConflict`, impl, called from
  `BoundedContextImpl.execute(command, Execution)`). A component's context (`AutomationContext`,
  `TranslatorContext`) forwards the `Execution` as it is, under its own tracing, so the retry runs
  where the attempts are made, and `Reaction` (a policy) asks for it the same way
- **Only `OptimisticLockingException` is ever caught.** `BusinessException`,
  `IllegalArgumentException`, `IllegalStateException` and `EventStorageException` propagate from the
  attempt that raised them — the taxonomy in WHERE-VALIDATIONS-GO.md demands opposite responses per
  type, and a retry that ends in a `BusinessException` is the helper *working*: under the
  empty-boundary uniqueness pattern the conflict means someone else claimed the name, and the
  re-decide is what turns that into the business rejection
- **`RetryPolicy` is `maxAttempts` and nothing else** — no delay, deliberately. A conflict is cleared
  by re-reading, not by waiting; the one conflict that persists (a Postgres visibility stall, see the
  eventstore's CLAUDE.md) lasts minutes and no seconds-scale backoff clears it, which is also why
  attempts are bounded rather than looped. No sleep also means no interrupt handling. Backoff has its
  home at `Automation.delayBeforeNextBatch`, a different granularity for a different failure
- **Exhaustion rethrows the last conflict unchanged**, earlier ones attached as suppressed — existing
  `catch ( OptimisticLockingException )` code keeps working, and `getSuppressed().length` says how
  many attempts it took. No wrapper type, matching the eventstore's refusal of a common root
- **No new observability event.** Every attempt runs through `DCBModule` as an ordinary execution, so
  each conflict emits its own `CommandFailedOnOptimisticLocking` and is its own observed
  `CommandExecution` answering `Conflicted` — a consumer counts attempts. An exhaustion event would have forced the loop into the impl for a fact
  that is derivable
- **The same command instance is re-executed**, so a command holding mutable state across `execute()`
  calls, or building its decision models in its constructor, is not safely re-executable — idiomatic
  commands hold immutable inputs and construct their models inside `execute()`. Nothing enforces this.
  An idempotency key is carried unchanged into every attempt: a conflicted append stored nothing, so
  the key is unconsumed, and a concurrent duplicate surfaces as `Optional.empty()` — success for an
  at-least-once caller
- **Inside an automation's `handle()` this is the complement, not a contradiction, of the item-level
  policy**: `AutomationProcessor` deliberately never hands an item to `handle` twice within a batch,
  saying a failure worth retrying in milliseconds "belongs inside handle()" — this is that retry. A
  conflict cleared in-handle never reaches `onFailure` and never abandons the batch
- `ExecuteWithRetryTest` pins all of it (success after a conflict, exhaustion with suppressed
  conflicts, the default policy, the `BusinessException` outcome, non-conflicts never retried, the key
  surviving the retry, the `CommandWithResult` twins);
  `AutomationExecuteWithRetryTest` pins the in-handle use end to end; `RetryPolicyTest` pins the
  validation

**A business rejection and a failure are two events in the observability record, because they want
opposite responses:**
- `DCBModule` reports every outcome of a command execution as its own `BoundedContextEvent`:
  `CommandExecuted`, `CommandFailedOnOptimisticLocking` for the conflict, `CommandRejected` for a
  `BusinessException`, and `CommandFailed` for everything else. The catch clauses are ordered from the
  most specific outcome to the catch-all, on both execution paths (`Command` and
  `CommandWithResult`), and the exception is rethrown unchanged in every case
- **`CommandRejected` carries the reason and no `Failure`.** The rule's message is the whole account
  of a rejection: the exception type is always the business exception, and a stack trace would only
  say where in the command the rule sits. The alternative — one `CommandFailed` for the rejection and
  the bug alike, which is what a catch-all on `RuntimeException` produces — loses because
  `StreamAppendingBoundedContextListener` then writes a rendered stack trace into the store for every
  customer with insufficient funds, and a dashboard cannot alert on failures without alerting on
  rejections too. `BusinessException` is what lets a caller tell the two apart in a catch block; the
  event is the same distinction for an observer. Alert on `CommandFailed`, chart `CommandRejected` by
  command and reason
- **The rejection is recognised by the exception the command itself threw.** A `BusinessException`
  thrown from inside a decision model's `when` arrives wrapped by the projector and is reported as a
  `CommandFailed`, deliberately: a rule judged while history is read is a rule in the wrong place
  (the read path accepts, the write path validates — WHERE-VALIDATIONS-GO.md), and a failure with a
  stack trace is what says so. A rule thrown as an `IllegalStateException` is reported as a failure
  for the same reason: the kernel cannot tell it from a bug, which is why the examples throw
  `BusinessException`
- **Nothing is retried differently.** A retrying `Execution` catches only the conflict, so a retry that
  ends in a rejection reports one `CommandFailedOnOptimisticLocking` per conflicted attempt and then
  one `CommandRejected` — each attempt observable under its own outcome, as before. The observer sees
  the same: one `CommandExecution` per attempt, whatever its outcome
- `CommandFailedTest` pins the rejection for both command shapes, that the stored document carries
  the reason and no stack trace, and that a rule thrown from inside a decision model is a failure;
  `ExecuteWithRetryTest.aBusinessRejectionByTheReDecidePropagatesAsTheOutcome` pins the retry's record

**Which read model to reach for is written down for users, and it is the same order to advise in.**
[CHOOSING-A-READ-MODEL.md](CHOOSING-A-READ-MODEL.md) carries the ladder — decision model, live model,
cached for the keys being read, bound the replay, eventually consistent in memory, eventually consistent durable, seeded read,
snapshots — with what each step buys and costs, plus the shapes to steer away from. The sections below
are the *why* of each mechanism; that file is the *which*, and it is the one a user reads first. Keep
the two in step rather than restating one in the other, and when advising on a read model, say which
rung it is on and what would justify the next. [READ-MODEL-MANUAL.md](READ-MODEL-MANUAL.md) is the
tutorial-form walk up the same ladder (one chapter per rung, banking examples worked through) — the
same keep-in-step-via-links rule applies to it.

**Where a validation goes is written down for users too, and it is the same order to advise in.**
[WHERE-VALIDATIONS-GO.md](WHERE-VALIDATIONS-GO.md) carries the ladder — value objects, input checks,
decision-model rules and the DCB re-check, the empty boundary for uniqueness, the edges (translators,
automations, idempotency keys), evolving a rule — with the one sorting rule stated up front: a
validation runs before events exist, or never; the write path validates, the read path accepts. The
sections in this file and the eventstore's are the *why* (poison events, the lock filter, failure
containment); that file is the *which*, and the same keep-in-step-via-links rule applies. Two of its
stances to hold in code review: a record carried inside an event payload keeps a lenient canonical
constructor and validates in its static factory (never a throwing compact constructor — Jackson
reconstructs payloads through the canonical constructor on every read of history), and business-rule
rejections in commands throw `BusinessException`, keeping them distinguishable from bugs — never
`IllegalStateException`, which is what a bug throws. The banking example's `WithdrawCommand`,
`DepositCommand` and `CloseMonthCommand` are the shape to copy: `BusinessException.when(condition,
message)` per rule, straight after `decisionModels(...)` — for what makes no sense; a rule people may
break under conditions is a business rule with an enforcement level (below).

**Business rules with an enforcement level: checked by the command, judged by the kernel.**
[BUSINESS-RULES.md](BUSINESS-RULES.md) is the user-facing guide; keep it in step via links, and when
advising on a rule, say which of the two kinds it is and, for a behavioral one, which level. The
framework half lives in `org.sliceworkz.eventmodeling.rules` (api) and `RuleBook` + `DCBModule` (impl).
- **Two kinds of "no", after SBVR.** A request that makes no sense (the account does not exist, the
  period is closed) is a *definitional* rule and stays a `BusinessException`, thrown on the spot: no
  override can make it meaningful, and reporting it as a rule would put a decision in front of the user
  where there is none. A rule people *can* break is *behavioral* and carries an `EnforcementLevel`:
  `STRICTLY_ENFORCED`, `DEFERRED_ENFORCEMENT`, `PRE_AUTHORIZED_OVERRIDE`, `POST_JUSTIFIED_OVERRIDE`,
  `OVERRIDE_WITH_EXPLANATION`, `GUIDELINE`. A `BusinessRule` is an id (wire format: override key, stored
  in every `RuleViolation`, tag value), a statement (wording, not stored) and a level (policy, kept out
  of the identity — equality is on the id — because SBVR has a level change without the rule changing).
  `BusinessRule.of` defaults to strictly enforced: a rule nobody relaxed is enforced
- **`context.check(rule, violated, message)` never throws; the kernel judges after `execute` returns**,
  in `DCBModule.enforceBusinessRules`, before anything is appended. That is what lets one execution
  report every violated rule at once, and what makes `evaluate(...)` the same code path minus the append.
  A command raises its events as if everything were allowed and records `context.ruleViolations()` in
  the payload; a violation that stops the execution becomes a `RuleViolationException`, so the events
  are never stored. A `check` or `overridableWhen` after `ruleViolations()` was read is an
  `IllegalStateException` (a bug, `CommandFailed`): the recorded violations must be the judged ones.
  `check` is on `CommandContext`, where the decision models are read
- **`RuleViolationException extends BusinessException`**, so everything that tells a rejection from a
  bug keeps doing so: `CommandRejected`, a retrying `Execution` leaving it alone, `businessError()` in the
  harness. It carries the `Evaluation` a preview would have answered, so an HTTP binding answers a
  rejected `POST` (422) with the same shape a `QUERY` preview returns
- **Who may override is the command's decision, through `RuleCheck.overridableWhen(authorized, whyNot)`,
  on its decision models.** It is usually a subtle rule of its own — a quota per actor per day, a role
  granted through events — and taken there it sits inside the consistency boundary: two overrides racing
  past a quota cannot both succeed, the second conflicts and its retry re-decides. The alternative — an
  override policy on the builder — loses because it reads no history, sits outside the boundary and
  escapes the command's tests. Defaults: a pre-authorized override authorizes nobody unless the command
  says so; post-justified and with-explanation are open to whoever asks unless narrowed. The actor is
  `CommandContext.actor()`, read from the `Tracing` — the same value as the `x-actor` tag
- **Overrides are an input of the command** (`Overrides`, exposed by `implements Overriding`; a record
  component `Overrides overrides` suffices), not an `execute` parameter and not a field of `Tracing`.
  No `execute` signature changes, and whatever builds a command without a user
  (automations, translators, retries, tests) overrides nothing. `Tracing` loses because it continues
  down a flow into translators and correlated automations, and an override must never reach a step the
  user did not see. A request for a rule that is not violated is ignored and records nothing
- **What an execution going ahead with violations records, twice**: the `RuleViolation`s the command put
  in its payload (the business fact, and the only place free text such as an explanation belongs), and
  the rule tags the kernel adds to every event of the append whatever the payload says —
  `x-rule-overridden` on every override, plus `x-rule-justification-pending`, `x-rule-deferred`,
  `x-rule-not-followed` (`RuleTags`). The tags are what a quota decision model
  (`RuleTags.overriddenBy(actor, rule)`, together with `Tracing.actorTag`), a follow-up todo list and an
  auditor query by. The actor is not repeated in the payload: it is the `x-actor` tag
- **`RuleViolation` is a payload record, and its derived methods carry no `get`/`is` prefix** — a JSON
  mapper takes a prefixed method for a property, writes it into every stored event and then refuses to
  read it back under `FAIL_ON_UNKNOWN_PROPERTIES` — so it is `overridden()`, never `isOverride()`.
  Its canonical constructor is lenient, as every payload record's must be. `RuleJudgement` does expose
  `overridable` and `explanationRequired` as JSON properties, deliberately (`@JsonProperty`), since a
  front end lays its widgets out by them; `@JsonIgnoreProperties(ignoreUnknown = true)` lets it read back
- **`evaluate(command)` on `CommandEvaluationCapability`, filed on `ApplicationCapabilities`**, for the actor
  of the bound `TracingScope`:
  the command run as an execution, judged, nothing appended, no idempotency key resolved, no
  `CommandExecuted`/`CommandRejected` emitted (a front end may evaluate per keystroke; the monitoring
  record is of what happened), a `BusinessException` the answer `REJECTED` with the judgements made
  before it. Observed as `Observation.CommandEvaluation` → `Outcome.Evaluated`. Automations and
  translators have no user to preview for, so their contexts do not carry it. Bound to HTTP it is the
  `QUERY` method on the resource a `POST` executes on — safe, idempotent, same body; `OPTIONS` loses
  (resource capabilities, CORS preflight, no body semantics), and so does a dry-run flag (one method
  meaning two things)
- **The levels enforced after the fact need no machinery beyond the recorded violation and a link back
  to it**: the follow-up of a post-justified override or a deferred enforcement is an ordinary read model
  or todo list selected by the kernel's tag, subtracting the event that finishes it (the banking
  `justifywithdrawal` and `excessbalance` slices). The command that finishes it says so with
  `context.justifies(rule, eventId, text)` / `context.enforces(rule, eventId, note)`: the kernel tags every
  event of the append `x-rule-justified:<rule>@<event id>` / `x-rule-enforced:<rule>@<event id>`
  (`RuleTags.justified`/`enforced`), and hands back a `RuleFollowUp` payload record for the command to
  record, which is where the text belongs. **The link is what makes an obligation auditable from outside
  the domain**: the pending tag stays on the original event for good, and the event that settles it is a
  domain event nothing but the domain could otherwise recognise. One tag holding rule *and* event, rather
  than a rule tag beside an event tag, because an append may settle several obligations and two separate
  tags would pair every rule with every event. The kernel does not read the event again — whether it
  needs a follow-up is the command's decision on its decision models, as everywhere — and a follow-up in
  an execution that raises nothing is an `IllegalStateException`, since the link would be stored nowhere
- **The use of the rules is reported for an auditor, not only enforced.** `BoundedContextBuilder.businessRules(...)`
  declares the rulebook (accumulating, so a slice declares the rules it checks from `configureCommand`;
  two different declarations of one id are an `IllegalArgumentException`), announced as
  `BoundedContextStarting.businessRules` — the only place a rule never violated, and any rule's statement,
  is visible outside the code; `null` there is an event from before, not an empty rulebook. A rejection on
  the rules carries `CommandRejected.ruleJudgements`, so who tried to go past which rule is read without
  parsing the reason (empty for a `BusinessException` the command threw itself). The dashboard's Business
  Rules screen is built on exactly these three and the rule tags
- `BusinessRuleEnforcementTest` pins every level, the command's authorization and its defaults, what is
  recorded and tagged, the evaluation (nothing appended, no key spent, not an execution in the
  monitoring record, observed), the actor, and — per backend — an override quota taken on the rule tags
  and two overrides racing past it; `BusinessRuleJsonTest` the two JSON shapes; `BusinessRulesTest` in
  the api module the value types and that the exception survives serialization;
  `BusinessRuleAuditTrailTest` the follow-up link, the judgements on a rejection and the announced
  rulebook, including through a monitoring stream and on events stored before they existed

**What the domain tells a person is a `BusinessMessage`, which a front end words in the person's own
language.** [BUSINESS-RULES.md](BUSINESS-RULES.md), section 12, is the user-facing guide; keep it in step
via links. `BusinessMessage` (api, `commands`, beside `BusinessException`) is a `code` (a single token, wire
format: what a front end looks its wording up by; `null` for a message nobody translates), `arguments`
(typed, a sealed `Argument`: text, count, decimal, date, moment, money, choice, field, list, message — a
nested message worded by its own code, its personal data treated as the outer one's — personal,
sealed-personal, omitted) and an English `fallback` naming them in braces, which `text()` renders without a
locale and which is the exception's message.
- **Where it goes**: `new BusinessException(BusinessMessage)`, `BusinessException.when/because(..., BusinessMessage)`,
  `whenMissing(value, field)` (the one generic `required` message, an argument of type `field`),
  `CommandContext.check(rule, violated, BusinessMessage)` and `RuleCheck.overridableWhen(boolean, BusinessMessage)`.
  Reported beside the text everywhere the text was: `RuleJudgement.businessMessage`/`reasonMessage`,
  `RuleViolation.businessMessage`, `Evaluation.rejectionMessage`, `CommandRejected.businessMessage`. The
  alternative — translating on the server from the request's language — loses because every context would
  carry catalogs the front end already owns, and a violation stored in an event would be frozen in one
  language, where a code and arguments render history in the reader's
- **Plain text stays exactly as it was.** The `String` forms remain (the interface methods default to the
  message forms), and a message without a code or arguments (`structured()` false) is reported as none:
  `RuleBook`, `Evaluation.rejected`, `RuleViolation`'s constructor and `CommandRejected` all leave the
  message `null` for it. That is what keeps `new RuleViolation(...)` assertions written before messages
  existed equal to what the kernel records. Every record kept its earlier constructor. The one source
  incompatibility is a literal `null` passed where both overloads apply (`overridableWhen(true, null)`),
  which needs a cast
- **Arguments travel as strings where JSON has no type** (ISO dates and moments, decimals and amounts as
  written), so the client receives the same shape whichever JSON mapper the deployment uses; the server
  never formats with a locale
- **Personal data is sealed where it is stored and left out where it cannot be erased.** `personal(name,
  value, DataSubject)` goes to the person who asked as it is; `RuleViolation`'s compact constructor
  `sealed()`s the message (a `SealedPersonal` holding a `Shreddable<String>` under the subject) and the
  recorded `message` is the text `withoutPersonalData()`; `CommandRejected`, the `Rejected` and
  `ReactionRejected` observations and the policy log line use `messageWithoutPersonalData()` (an `Omitted`
  naming only the subject). `opened()` turns a message read back from history into what a response carries.
  `BusinessMessage.toString()` never prints personal data. The `Subject` record is the `DataSubject` in a
  form Java serialization survives, since `RuleJudgement`/`Evaluation` ride in a serializable exception
- **No codec is needed to register the events, only to store a personal argument.** The eventstore finds a
  `Shreddable` statically through record components and type arguments, not through a sealed interface's
  permits, so `List<RuleViolation>` in a payload declares none; a `SealedPersonal` appended without a codec
  meets the eventstore's refusing serializer and the append fails, nothing stored. The alternative — a
  `Shreddable` component on `RuleViolation` itself — loses because every context recording violations would
  then need shredding configured, whether or not it ever stores personal data
- `BusinessMessageTest` (api) pins rendering, validation, the three forms of personal data and the
  serialization of a rejection; `BusinessMessageThroughABoundedContextTest` the caller's answer, the sealed
  and erasable recorded violation, the monitoring record, `whyNot`, and a context without shredding;
  `CommandTestErrorAssertionsTest` the harness's `businessError(BusinessMessage)`

**How a read model is projected has to be said out loud.** `builder.readmodel(X.class)` and
`builder.readmodel(instance)` register, but `build()` rejects either unless `.live()` /
`.eventuallyConsistent()` (or `.snapshots(...)`, which implies live) was called, naming every offender
at once. The verb is redundant with the overload — a class can only be live, an instance only
eventually consistent — and that is the point: a mode that follows silently from which method was
called is one nobody had to decide, while the difference between the two is one every caller of that
read model lives with. **Registration stays eager on purpose**: registering lazily from `live()` would
turn a forgotten verb into a read model that silently is not there, trading a mistake caught at build
time for one that surfaces as a failing read. `ReadModelModeIsExplicitTest` pins it.

**ReadModels:**
- Implement `ReadModel<DOMAIN_EVENT_TYPE>`, which is the eventstore's `Projection` plus a name and a
  storage class
- Handle events in `when(Event<DOMAIN_EVENT_TYPE> event)`: the domain event is `event.data()`, the
  tags, timestamp and reference sit beside it. **There is one `when`, and it takes the `Event`.** The
  eventstore's `EventHandler` has one abstract method, and every component built on it here —
  `ReadModel`, `TodoListReadModel`, `SeededReadModel`, `DecisionModel`, `Dispatcher`, `Aggregate` —
  has the same one. The alternative — a payload-only `when(D)` beside it, with `ReadModel` hiding the
  metadata and a `ReadModelWithMetaData` exposing it, a `DecisionModelWithoutMetaData` beside
  `DecisionModel`, and the same pair on the eventstore's handler and projection — loses because two
  methods of one name on one object, one to call and one to implement, is a split the compiler never
  enforces, because a read model over `Object` (the dashboard's analytics model) then has
  `when(Object)` and `when(Event<Object>)` where an `Event` *is* an `Object`, and because every
  interface in the ladder had to exist twice for one `.data()` call. A payload-only convenience, if
  ever wanted, gets a distinct method name, never an overload of `when`; the reasoning is on the
  eventstore's `EventHandler`
- Can be queried via `boundedContext.read(ReadModelClass.class, ...)`
- **`read(X.class)` with no parameters answers the registered instance of an eventually consistent read
  model**, so the slices of a context share one read model that one of them registers: the others read
  it by its class, and get the instance its projector keeps current rather than a projection made for
  the read. Nothing is projected or observed — it is handing out a reference, which a caller may keep.
  `ReadModelModule.read` decides it on the exact class, the way a live registration is keyed, and
  refuses rather than guesses where the call cannot say which answer is meant: a class registered
  eventually consistent under several `readmodelName()`s, read by its class alone; parameters for a class
  registered only eventually consistent (parameters select a live constructor); and no parameters for a
  class registered both live and eventually consistent. Registering a class both ways stays allowed,
  read live with parameters as it always was — the alternative, refusing that at `build()`, loses because
  it breaks registrations that never read the instance by its class. **One instance registered twice is
  one read model**: a slice registers the read model its endpoints read from `configureCommand` *and*
  `configureQuery`, so it exists wherever either aspect runs, and an instance running both makes both
  registrations — `build()` keeps one by identity, so it is one projector and no duplicate bookmark name.
  Two different instances under one name stay refused by `ProcessorNames`. The alternative to the read —
  a slice handing its instance to the others through an unmonitored port binding or a static holder —
  loses because a port names something outside the context and a holder is plumbing the framework
  should own. Commands (`CommandContext.read`), publishers and `readUnbounded` stay live-only: an
  eventually consistent read model is no decision input and no bounded read. `EventuallyConsistentReadTest`
  pins it
- **A read is typed by the class it asks for.** `read` is declared
  `<R extends ReadModel<? extends D>> R read(Class<R>, Object...)`, on `ReadModelCapability`,
  `UnboundedReadModelCapability` and the command's `CommandContext` alike, so
  `read(AccountDetails.class, id)` *is* an `AccountDetails`: assignable, chainable
  (`read(X.class, id).details()`) and `var`-able without a cast, and assigned to an unrelated type a
  compile error. The bound keeps the class argument constrained to the context's own read models, as it
  was. The alternative — a free `<T> T` on the result, inferred from whatever the caller assigns it to —
  loses because `String s = bc.read(AccountDetails.class, id)` then compiles and fails as a
  `ClassCastException` at the call site, on a method whose argument said exactly what would come back;
  the impl casts through `readModelClass.cast(...)` for the same reason. The constructor `params` stay
  an unchecked `Object...`: which parameters a read model takes is a property of its constructors, and
  the class argument alone does not say. `ReadModelCapabilityTypeParameterTest` in the api module pins
  the acceptances and the rejections by running javac against probe snippets
- **A live read model is constructed by the parameter *types* a read passed, not by their count.**
  `LiveModelConstructors.select` takes the constructors this framework can reach, keeps the ones every
  argument fits, and where several fit picks the most specific — Java's own overload resolution, with an
  exact match on an argument's runtime type beating a widening one so `(int)` does not tie with `(long)`
  for a `5`. The alternative — the first declared constructor of the right arity — loses because
  `getDeclaredConstructors()` promises no order, so a read model with two constructors of one arity is
  projected through whichever the JVM listed first, a choice that can differ between recompiles and that
  no test pins, since a passing suite has only ever seen the order it got. `MockReadModel` in the test
  module is that shape already: `(String, List)` beside `(String, ReadModelStorage)`. What is left over
  is refused rather than decided by array order, and every refusal names the read model, the argument
  types as passed and the constructors that were weighed — an argument the chosen constructor cannot
  take used to arrive as `newInstance`'s bare `argument type mismatch`, naming none of the three.
  Accessibility is part of the match rather than an afterthought: a constructor the framework cannot
  call is excluded and named in the failure, instead of being selected and failing inside `newInstance`
  with an `IllegalAccessException` that says neither which constructor nor why. Nothing is made
  accessible — the framework is the only thing that constructs a live read model, so one it is meant to
  use is one it can see
- **Ambiguity is refused at the read; being uninstantiable is refused at `build()`.** Which of two
  constructors fits is a property of the arguments — `MockReadModel`'s two two-argument constructors take
  unrelated types, so no read of it is ambiguous — so a build-time rejection of same-arity constructors
  would refuse read models that can never be read ambiguously. What does not depend on the arguments is
  refused where the registration is: `rejectLiveReadModelsThatCannotBeInstantiated` names a live read
  model class that is abstract (an interface or a base class registered where an implementation was
  meant) or declares no constructor the framework can reach, every offender at once, as
  `rejectReadModelsWithoutAChosenMode` does for a mode nobody chose. Both are dead on arrival — every
  read of such a class fails — so the build is where they belong. `LiveModelConstructorSelectionTest`
  pins the resolution and `LiveModelConstructionThroughAReadTest` that a read really is constructed
  through it and that the build-time rejection fires
- A read model declares where it keeps its state via `ReadModel.storage()`, returning a `ReadModelStorage`:
  - `EPHEMERAL` (default): in-memory, gone with the process. Every instance projects its own copy and stale bookmarks are dropped at startup
  - `LOCAL`: durable but private to one instance. Every instance projects its own copy and resumes from its own bookmark
  - `SHARED`: durable storage the whole deployment reads and writes. A single elected leader projects
- The storage class also decides how the read model is projected, so registration does not repeat it:
  `builder.readmodel(readModel).eventuallyConsistent()`. `SqlReadModelProjector` derives it from its
  DataSource (in-memory H2 → `EPHEMERAL`, anything else → `SHARED`); override `storage()` for a
  database that is durable but private to one instance
- `boundedContext.start()` does not return until every `EPHEMERAL` read model has been projected completely, so those are usable right after start. `LOCAL` and `SHARED` read models keep their bookmark and catch up in the background without blocking startup. The wait has a safety timeout (default 5 minutes, `-Dsliceworkz.eventmodeling.readmodel.ephemeral.projection.timeout.ms=...`) after which startup continues with a warning

**A projector's lifecycle is reported, because its silence means two opposite things:**
- **`EventuallyConsistentReadModelUpdated` is raised only by a catch-up that handled something**, which
  is right — an idle projector emitting per poll would be a heartbeat nobody asked for — but it leaves a
  read model that is up to date and one whose projector died looking identical from outside, for as long
  as nobody appends. That was the whole observable difference between "nothing to do" and "quietly going
  stale", and it was a WARN line in a log file
- **`ReadModelProjectorStarted` / `ReadModelProjectorStopped` are the pair to fold to answer "is it still
  projecting"**, the later of the two winning — deliberately the same shape as
  `AutomationStarted`/`AutomationStopped`, since it is the same question. `Started` is emitted on the
  ordinary path for every eventually consistent read model when its context starts, so one whose stream
  holds nothing for it is announced from startup instead of never
- **`ReadModelProjectorFailed` reports the retrying state, once per fruitless round.** A projector now
  contains a failure the way an automation contains a failing item — see "A projection failure is
  retried" below — so "running, retrying and getting nowhere" is a state that exists and has to be
  reported. The rate is bounded by the backoff, `consecutiveFailedRuns` travels with the event so the
  consumer picks its own alerting threshold, and there is no matching "recovered" event: recovery shows
  as the next `EventuallyConsistentReadModelUpdated`. `ReadModelProjectorStopped` now means retired on a
  **permanent** failure — a poison event, a closed storage, a fenced-out leadership — the state where a
  human has to act, restartable through `ProcessorAdminCapability` without restarting the context
- **`readModelType` on the start event is the only place the storage class is stated before anything has
  been projected.** The slice inventory on `BoundedContextStarting` declares a read model's name and the
  aspect it was registered in, but not where it keeps its state — which is what decides whether every
  instance projects its own copy or one elected leader projects for the deployment. A consumer that had
  to wait for the first update to learn that learned it last for exactly the read models it most wanted
  to know about
- **Not emitted at shutdown**, the same asymmetry `AutomationStopped` and the leadership events keep:
  `BoundedContextStopping` already says it for everything at once, which leaves `ReadModelProjectorStopped`
  meaning the one state worth alerting on — a read model that stopped taking events while the context
  serving it is up. A `SHARED` read model's projector standing by is likewise not a stop:
  `LeadershipAcquired`/`LeadershipReleased` report that axis, and `Started` says the processor exists and
  is willing, not that it is the one projecting
- The mechanism is `ProjectorProcessor.ProjectorListener` (`onStarted`/`onRun`/`onFailed`/`onStopped`,
  all defaulted), which replaced the `RunListener` that only carried `onRun`. `ProjectorProcessor`
  projects read models, translators and dispatchers alike and has no business knowing which, so it
  reports to its module and the module names the events — `ReadModelModule` the read model trio,
  `InboundModule` `TranslatorStarted`/`TranslatorFailed`/`TranslatorStopped`, `OutboundModule` the
  `Dispatcher…` trio and `PublisherModule` the `Publisher…` one. A run that handled something is reported
  too — `EventuallyConsistentReadModelUpdated`, `DispatcherProcessed`, `PublisherProcessed`, from `onRun` —
  which is what lets a board follow a backlog as it moves rather than on its next poll. The inbound and
  outbound modules used to pass no listener at all, so a dead dispatcher —
  deployment-wide silence toward an external system, since a dispatcher is the outbound stream's only
  publisher — was two log lines and no bounded-context event. Every delivery is contained by the
  processor — `onRun` runs *inside* the projector loop and `onStopped` on a path already handling a
  failure, where a throw would replace the failure being reported with the reporting of it
- `ReadModelProjectorLifecycleTest` pins the read model half: an idle read model is announced and never
  updates, the storage class travels with the event, a poison projection reports the cause (not the
  `ProjectorException` wrapping it) together with the event it died on and is never also reported as
  retrying, and shutdown reports nothing per read model. `TranslatorLifecycleTest` and
  `DispatcherLifecycleTest` pin the other two kinds, including their transient-failure recovery

**A projection failure is retried with backoff; only a failure retrying cannot help retires the
processor:**
- **The problem this solves.** One throwable out of a projection used to set the processor `STOPPED`
  for the life of the process — the same verdict for a poison event and for a two-second blip toward
  the database a read model writes into, on one WARN line, with a bounded context restart as the only
  way back. The failure the eventstore taxonomy calls *possibly transient* is the common one, and it is
  precisely the one that self-heals if anyone retries
- **A processor reads its event-store bookmark once, before its first execution, and the framework
  says so itself rather than taking the eventstore's default.** The eventstore's bookmark builder
  defaults to reading the bookmark before *each* execution, and a projector in that mode follows a
  bookmark removed or rewound by hand: an absent bookmark resets its position to the start of the
  stream and the next run replays everything. `ProjectorProcessor.createProjector` sets the
  frequency on both branches — `readBookmarkOnce()` for a processor on the shared bookmark,
  `readBookmarkOnRequest()` for a `SelfBookmarkingProjection` whose bookmark is written and never
  read — because the processor owns the bookmark it writes: it resumes from it at start and re-seeds
  on promotion, and nothing else is meant to move it underneath a running processor. Left to the
  default, an operator removing a bookmark to rebuild a read model, or the framework dropping an
  `EPHEMERAL` one, would replay history into a read model that already holds it, with nothing to say
  so; every other `Projector` the framework builds (live models, decision models, aggregates, the
  management stream) has no reader, so the default is moot there. `ProjectorBookmarkReadOnceTest`
  pins it: a bookmark removed under a running processor is not followed
- **Retrying never skips an event, which is what makes it safe to do by default.** The eventstore's
  `Projector` rolls its cursor back to the start of a failed batch before throwing, and no bookmark is
  placed for it — so the next `run()` re-offers exactly those events. A retry has the same at-least-once
  semantics a context restart always had; `BatchAwareProjection`/`PublishingReadModel`/
  `SqlReadModelProjector` remain the answer where a re-offered event must not double-apply
- **The classification is a closed list of permanent causes, everything else retries.** Permanent —
  `ProjectorException.getCause()` being `EventDeserializationException`, `EventSerializationException`,
  `EventStorageClosedException` (checked before its parent `EventStorageException`, which is exactly the
  retryable kind), `StaleLeadershipException` (the stored fencing token only grows; retiring is what
  hands the lease back) or `IdempotencyKeyConflictException` (a translator's batch mixing stored and
  new keys is refused whole and identically on every attempt; the eventstore extends it from
  `RuntimeException`, not `EventStorageException`, because it is never worth retrying) — stops the
  processor as before. `ProjectorPermanentFailureTest` pins the list. Everything else, including whatever the
  projection's own code throws — a dead target database and an outright bug are indistinguishable from
  here — is retried: of the two ways to be wrong, retrying a bug is a *visible* stall (a climbing
  `consecutiveFailedRuns`, one `…Failed` event per round) where stopping on an outage was a read model
  that never came back. `ProjectorProcessor.isPermanentFailure` is the list
- **The backoff mirrors the automation's**: initial delay doubling to a cap (defaults 10s → 5min),
  overridable with `-Dsliceworkz.eventmodeling.projector.retry.initial.ms` /
  `-Dsliceworkz.eventmodeling.projector.retry.max.ms` (read when the context is built — also the test
  seam). The wait is a deadline loop deliberately immune to the bare `notify()` an append delivers, for
  the same reason the automation's `backOff` is: released by traffic, a failing projection would retry
  at the pace of the very stream feeding it. The counter resets on a completed run, on a demotion (a
  standby retries nothing, and a re-won lease deserves fresh attempts), and on an explicit `start()`
- **A leader that keeps failing yields its lease** after 3 consecutive failed runs
  (`Processor.shouldYieldLeadership`): its trouble says nothing about the standby's connectivity, so the
  elector demotes it (`LeadershipReleased`, reason `PROCESSOR_FAILING`), releases the lease, and stands
  this instance out of that election for one ttl before contending again — so with nobody to yield to,
  the sole instance re-acquires and keeps retrying, and two failing instances ping-pong at most about
  once per ttl. Deliberately not implemented for automations: their backoff already paces a failing
  leader and their failures are contained per item under the automation's own policy
- **The promotion path is paced too.** A reseed (`createProjector` → `resumeFrom()`) hits the read
  model's own database and throws *outside* the projector run; the loop's catch-all used to go straight
  round again at thread speed. It now waits a poll interval — and the reseed flag is cleared only after
  the rebuild succeeds, so a failed reseed is reseeded again rather than running the stale cursor it
  exists to replace
- **`start()` is never held hostage by an outage**: the first transient failure releases
  `awaitInitialProjection`'s latch, exactly like a catch-up overrunning the ephemeral startup timeout —
  the read model keeps catching up in the background once the cause clears
- **A retired processor is visible and restartable without a context restart**, through
  `ProcessorAdminCapability` on the bounded context — the projector counterpart of
  `AutomationAdminCapability`, covering read model projectors, translators and dispatchers in one
  surface since the operator question is identical. `processors()` returns a `ProcessorStatus` per
  processor (kind, name, component class, storage, running, leader, `consecutiveFailedRuns`,
  `lastFailure`, and `stoppedBy` — kept apart for the same reason `AutomationStatus` keeps them apart);
  `restartProcessor(kind, name)` mirrors `restartAutomation`: `false` when already running,
  `IllegalArgumentException` naming the known names otherwise, addresses the instance it is called on;
  `stopProcessor(kind, name)` mirrors `stopAutomation` — a leader-only processor stopped by an operator
  hands its lease back exactly as one retired by a permanent failure does, the projector's position is
  untouched, and the stop is announced as the kind's `...Stopped` event with reason `OPERATOR` and no
  failure. What it is for: rebuilding an SQL read model (stop its projector everywhere, drop the tables,
  start it again — `restart()` re-seeds a `SelfBookmarkingProjection`'s projector from its own position
  as a promotion does, and `SqlReadModelProjector.resumeFrom()` runs `ensureTables()` first, so the
  tables come back and the stream replays, for every storage class; `SqlReadModelRebuildTest` pins it)
  or holding a dispatcher back while the system it publishes to is down,
  and a leader-only processor resumes via re-election. Restarting without fixing a permanent cause
  replays the same batch and stops again
- `ProjectorFailureRecoveryTest` pins the recovery: a transient failure recovers with nothing
  restarted, the counter climbs per round and starts a fresh streak after a recovery, a failed
  per-batch commit lands every event exactly once on the retry, and a failing reseed is paced.
  `ProcessorAdminTest` pins the admin surface, and `LeaderElectionTest` the yield (including the sole
  instance re-acquiring its own yielded lease) next to the permanent poison hand-over

**A durable read model keeps its own position, next to the state it projects:**
- **The problem it solves is a two-store commit with no transaction across it.** A read model writes its
  rows in its own database; the framework bookmarks its progress in the event store, *after* the commit.
  That ordering is right — a crash in the window costs a repeat, not a loss — but against a durable,
  shared read model a repeat is duplicated inserts and double-counted totals, permanently, with nothing
  raised. The window was never one batch either: the eventstore bookmark used to be written once per
  `run()`, so a catch-up that committed 2000 batches and died replayed all of them
- **`SelfBookmarkingProjection` is the answer, and `SqlReadModelProjector` implements it.** Every batch
  upserts the reference of its last event into a `<prefix>_projection_bookmark` table **inside the
  transaction that writes the rows**, so the state and the position become durable together and cannot
  disagree. Startup resumes from that table through `Projector.startingAfter(...)`, and the eventstore
  bookmark is written but never read (`readBookmarkOnRequest`) — it stays as the record an operator and
  the dashboard see, lagging the truth by at most one batch
- **An absent row means replay from the beginning, and deliberately does not fall back** to the eventstore
  bookmark. That is what makes "drop the tables to rebuild" work with nothing else to reset, and what
  stops a fresh database being handed a position describing rows it does not have. It also fixes a case
  nobody had reported: an `EPHEMERAL` H2 read model whose in-memory database outlived its bounded context
  (`CREATE TABLE IF NOT EXISTS` plus the framework dropping the eventstore bookmark) used to duplicate its
  whole history on a context restart within one JVM
- The table is created by `ensureTables()` **and** on first use, because the order is not ours to pick:
  the context asks a read model where to resume while building its processor, possibly before the feature
  slice has ensured anything. `tracksItsOwnBookmark()` opts out and puts the read model back on the
  framework's bookmark
- **Instances starting together on a new database all find their tables**: `CREATE TABLE IF NOT EXISTS` on PostgreSQL
  looks first and creates after, so the later of two sessions fails on a unique index of the catalogue. `ensureTables()`
  runs a statement again when it failed for that reason (SQL state `23505`, `42P07` or `42710`), which then does nothing.
  `SqlReadModelTablesMadeTogetherTest` pins it on PostgreSQL
- **`project()` should still be idempotent wherever it cheaply can be**, because this covers the
  framework's own replay and the steady state only — leader election keeps a second instance from
  projecting a `SHARED` read model, but a failover window is at-least-once: a leader paused past its
  lease can commit a batch the new leader repeats. The fencing token narrows that window to a zombie
  commit landing *before* the new leader is promoted — once it has resumed, a superseded leader's
  batch is rejected whole (see the fencing bullets under "Leader election") — but does not close it.
  Two helpers do it:
  - `updateOnce(...)` — an UPDATE that applies at most once per event per row. **There is no
    one-row-per-event assumption**: `EVENT_REF_COLUMNS` on a row mean "the newest event this row
    reflects", so the ordinary aggregate — `(customer_id, total_order_count, last_order_date)` fed by a
    stream of `OrderReceived` — is exactly its case, as is one event updating many rows
  - `insertIfAbsent(...)` — creates the aggregate row so `updateOnce` has something to guard, and
    **deliberately leaves the freshness columns at their zero defaults**. Writing the current event's
    reference there is the natural-looking mistake: the `updateOnce` that follows would find the row
    already marked with that event and skip it, so the first order of every new customer would create the
    row and never be counted
  - `insertOnce(...)` — for the append-style table (a log, a list, a dead-letter view), keyed on
    `last_event_id` so it works where two events legitimately produce identical-looking rows. One event
    inserting *several* rows is the case it cannot cover
- **The comparison is the total `(tx, position, index)` order, never `last_event_position` alone**, for
  the same reason `EventReference.happenedAfter` and the DCB check are: a position is a `bigserial` and a
  transaction id an `xid8`, assigned independently, so an event can carry a lower position than one that
  committed before it. A position-only guard silently *discards* events it should apply — worse than the
  duplication it was meant to prevent, and rare enough to reach production. This is why the helpers exist
  rather than the comparison being left to each read model
- **`insertOnce`/`insertIfAbsent` are a SELECT then an INSERT, not `INSERT ... WHERE NOT EXISTS`**, and
  that is not stylistic. H2 — what an ephemeral read model runs on — caches that subquery's result across
  executions of the same statement within a transaction, so the second call inserts a row the first had
  already inserted and dies on the unique index. It passes against PostgreSQL either way, which is exactly
  how such a thing reaches production. `SqlReadModelBookmarkTest.severalEventsInOneBatchEachAppendTheirOwnRow`
  pins it
- `SqlReadModelBookmarkTest` covers the positions and the helpers against a real database;
  `SqlReadModelSurvivesRestartTest` reproduces the crash window end to end through a bounded context
  (project, remove the framework bookmark, restart — the row count must not double) and fails with 50
  rows against 25 without the wiring. `SqlReadModelTest` exposes `projectedUpTo()` and
  `restartedProjector()` so a framework user can assert the same thing
- Needs the matching eventstore fixes to be complete: the bookmark is placed per batch, and a batch whose
  commit fails takes the projector's cursor back with it instead of skipping those events. See the
  eventstore's `BatchAwareProjection` notes

**A caching read model — in memory, for the keys being read (`CachingReadModel`):**
- **The gap it fills.** An eventually consistent in-memory read model holds every key there is, which
  does not fit ten million customers; a live model holds nothing and replays a key per read. A
  `CachingReadModel<D, KEY, STATE>` (api, `readmodels`) is the live read of a key, kept: a miss replays
  the key's events (`CacheKeys.narrow`), the projector folds every later event into the entries of the
  keys it is about (`CacheKeys.keysOf`), and the `CachePolicy` (`maxEntries`, optional
  `expireAfterAccess`, a `clock` for tests) lets the key read least recently go. `CacheKeys.byEntity(E)`
  is the keying to use: the entity's tag on both sides, so the two agree by construction. Registered as
  an instance, `.eventuallyConsistent()`, read by its class (`read(X.class).get(key)`); a live
  registration is refused at `build()` (`registerLiveModel`). Read `docs/design/caching-read-model.md`
  before changing the load or the routing; it holds the reasoning and the rejected alternatives
- **The one rule that makes it correct: a load the projector overtook reads the difference before it
  inserts.** The read model tracks `delivered`, the newest event `when` was handed (every relevant event
  at or before it has been delivered or never will be). A miss replays the key up to `head()` without
  the lock, then under it: when `delivered` is past that head, it replays the key after the head up to
  `delivered` — holding the projector at the lock, so nothing is delivered before the entry exists —
  and only then inserts. Every entry records the last event folded into it and folds nothing at or
  before it (`happenedAfter`, the total order), which makes the replay and a later delivery of the same
  event, and a batch re-offered after a failure, count once
- **The projector starts at the stream head**: it implements `SelfBookmarkingProjection`, and
  `resumeFrom()` answers the head and lets every entry go, which is right whenever the projector is
  rebuilt (construction, a restart). So a start replays nothing and warms nothing. `ReadModelModule`
  attaches the stream (`attach`) before the processor is built, since `resumeFrom()` asks it for the head
- **It degrades into a live model, never into a stale one.** `ReadModelModule`'s projector listener
  tells it `projectionFailing()` (`onFailed`, cleared by the next `projectionRunning()` from `onRun`)
  and `projectionStopped()` (`onStopped`, `onStoppedByOperator`, the module's `stop()`; cleared only by
  `projectionStarted()` from `onStarted`, since a run under way when the stop came completes after it).
  While either holds, nothing is held and every read loads without keeping what it loaded
- **A read of a key being loaded waits for that load** (`loading`, a future per key): one replay per
  key however many reads miss it at once; what the load threw reaches every waiter, and the next read
  loads afresh. `getIncluding` loads the key itself when the answer misses the write, never joining a
  load that may have read the stream before it
- **`getCurrent` is as current as a live read**, for a caller that may follow its own write without its
  reference: it takes `head()` first, and when `delivered` is behind it, reads the key's events after
  `delivered` up to the head into the held entry under the lock (`CatchUp`, skipping what the entry
  already folded). Usually nothing to read, since the projector lags by a notification. A key not held
  or let go meanwhile is loaded by a load of its own, never one started before the head
- **Every read is observed as `Observation.CachedRead`**, on the caller's thread, answering `CacheHit`,
  `CacheLoaded` (events read and folded, `caughtUp`, `held`) or `CacheLoadShared`; `ReadModelModule`
  hands the read model its observer and context name with `attach(source, observer, boundedContext)`
- **Its activity reaches the monitoring stream, summed per window**: `CachedReadModelReporter` (impl,
  one per `ReadModelModule` with a caching read model, a virtual thread from `start()` to `stop()`) emits a
  `CachedReadModelSummarized` per read model per wall-clock-aligned window of `CachePolicy.reportEvery`
  (default a minute) that had any activity — hits, loads, shared loads, events loaded and caught up, load
  time, evictions, expirations, failed updates, size — as the difference of the read model's cumulative
  `statistics()`, so the read model knows nothing of windows. The unfinished window is reported on
  `stop()`/`terminate()`, before the caches are let go and before `BoundedContextStopped`. A hit is
  reported nowhere else, so this is where a dashboard learns the hit rate. **A policy may also report each
  read** (`CachePolicy.reportEachRead()`): a `CachedReadModelRead` per read (key, `HIT`/`LOADED`/`SHARED_LOAD`,
  duration, events read, caught up, held), emitted by `ReadModelModule` through the read model's
  `ReadListener` on the reader's thread under its bound tracing, so the read sits in its request's flow as a
  live read's `LiveModelProjected` does. Off by default, since a hit is a lookup and this is a write per read;
  the windows are reported all the same and stay what the counts are taken from, so a reader never sums the
  per-read events. `CacheSettings.reportsEachRead` says which. `ReadModelProjectorStarted.cache`
  (`CacheSettings`: max entries, idle expiry, report window) says a read model is a cache before it is read
  once, `null` for any other and on an event stored before it existed
- **A fold that throws in the projector lets that key go** (`failedUpdates`) instead of failing the
  run: retrying the event would hold up every key; the key's next read replays it and fails to the caller
- **`STATE` is immutable**, as for `PublishingReadModel` — or, where a copy per event costs too much, a
  state that guards its own reads and writes, which `apply` changes in place; one `ReentrantLock` guards the entries and
  `delivered`, held per delivered event, per hit, and around a load's insert (with its catch-up) — a
  lock, not a monitor, because the catch-up reads from the store while holding it
- `CachingReadModelRulesTest` pins each rule by driving the read model by hand — the overtaken load
  through a stream whose `head()` answers an older reference, the double delivery, two keys in one event,
  LRU and expiry, a failing fold, failing against stopped, a shared load (and a failed one) through a
  stream whose `head()` blocks until released, `getIncluding` not settling for a load that started before
  the write, the observation; the published `CachingReadModelTest` base (testing module) drives it with a
  `Projector` the test runs, and `CachingReadModelTestRunsOnEveryBackendTest` is this repository's copy of
  what its user gets; the examples' `CachedBalanceReadModel` (on `BalanceFold`, step 11 of the
  closing-the-books example) and `CachedBalanceReadModelTest` are the worked example;
  `CachingReadModelInABoundedContextTest` pins it
  per backend through a context: kept current, no replay at start (the bookmark handled nothing), an
  operator stop degrading it and a restart restoring it, the live registration refused, and the
  summaries and the start event's settings through a real monitoring stream

**A seeded read model — as current as a live model, at the cost of the delta:**
- **The gap it fills.** A live model is always current and replays the whole history to be; an
  eventually consistent read model is already materialised and lags whatever its projector has not
  reached. Neither serves a read that is both too expensive to project live and too important to
  answer from a stale projection. A `SeededReadModel` is the two combined: it loads a base — the rows
  an SQL projector wrote, or the state an in-memory read model holds — and the framework projects it
  over **only the events after that base**. Registration is unchanged
  (`builder.readmodel(X.class).live()`); seeding is a property of the class, because unlike a snapshot
  there is nothing external to configure
- **One method, and it is the counterpart of `SelfBookmarkingProjection`.** `resumeFrom()` says where a
  *projector* resumes writing; `seed()` says where a *read* resumes projecting. Both answer with a
  position, and both are wrong in the same way if that position is not atomic with the state it
  describes. `ReadModelModule.projectLiveModel` calls `seed()` once, after construction with the read's
  parameters, and hands the result to `Projector.startingAfter(...)` — so the delta is paged, upcasted
  and ordered on the total `(tx, position, index)` order exactly as a full projection is. **A
  hand-rolled `query()` is what would risk the heap**: an unbounded query materialises its whole
  result, where the projector reads in batches of 500
- **Empty means "project everything", and that is the expensive mistake.** An account with no rows, a
  key absent from the model, a customer who has done nothing are all *no state loaded* plus
  `Optional.of(position)` — not `Optional.empty()`. Reporting empty for a base that exists is
  **correct**, so nothing fails and no test goes red; it just costs the entire event history on every
  read, and only once the stream is long enough to notice. This is why `LiveModelProjected` gained
  `seededAt`: a seeded read that reports no base looks exactly like an ordinary live model from the
  outside, and `metrics.eventsStreamed()` next to it says what that cost
- **The state and the position must be one observation**, and there are two supported ways to get one:
  - `SqlReadModelQuery.loadBaseAt(reader, loader)` for the SQL case. Rows and bookmark are two SELECTs,
    and whatever the projector commits between them lands in one and not the other — **read the
    bookmark first and the caller re-applies events its rows already contain; read it afterwards and
    the events committed in between are in neither the base nor the delta**. Both are silent, and which
    one you get depends only on the order the two reads happen to be written in. `loadBaseAt` reads the
    bookmark on either side of the load and retries while the two differ, which is sound because
    `SqlReadModelProjector` commits its rows and its bookmark in one transaction: an unchanged bookmark
    proves no batch landed. **Deliberately not an isolation level** — `REPEATABLE READ` would mean
    depending on something PostgreSQL and the H2 an ephemeral read model runs on do not implement
    alike, where this is portable and lock-free. The loader may therefore be called more than once and
    must *replace* what it loaded rather than add to it
  - `PublishingReadModel.published()` for the in-memory case, below
- **The fold has to be written once.** The base and the delta are projected by different code — an SQL
  `project()` writing rows, and an in-memory `when()` folding a DTO — and if they disagree the answer
  depends on how far the projector got, which is the one thing this exists to make impossible. Extract
  the rule as a pure function of `(state, event)` and use it from both sides (`BalanceFold` in the
  banking example is the shape). Where throughput forbids the read-modify-write that implies, keep them
  separate and pin the equivalence with a test
- **Two registrations are rejected at build time**, both silent failures otherwise: a `SeededReadModel`
  registered `eventuallyConsistent()` (that processor resumes from its bookmark, so `seed()` would never
  be called and the read model would look seeded and not be), and one registered with `snapshots(...)`
  (two complete answers to "where does this projection start", with no sensible precedence)
- **It buys the cost of a live model down, not the visibility rules away.** An event still in flight is
  withheld from every reader alike — on PostgreSQL by the `pg_snapshot_xmin` barrier — so a seeded read
  is exactly as fresh as a live model and no fresher. What it can offer that a live model cannot is
  proof: have the read model expose the reference it reached, and a caller that just executed a command
  checks its own write is included with `ReadModelResult.includes` — `upTo != null &&
  !write.storedEventHappenedAfter(upTo)`, never `write.happenedBefore(upTo)`, which is false exactly
  when the write is the newest event included
- `SeededReadModelTest` pins the property that matters — **the answer does not depend on how far the
  projector got** — from all three ends: a base that is behind, a base that is up to date, and no base
  at all. It also counts the delta, because a seed being ignored produces entirely correct answers and
  is otherwise invisible. `SqlReadModelSeedTest` pins the retry against a real database, including a
  batch committing in the middle of a base read

**`PublishingReadModel` — the in-memory base, and the template to copy:**
- Folds events into an **immutable** state and publishes that state together with the position it
  reflects, through a single volatile field, once per batch. Two problems, one answer: an ordinary read
  model mutates its own fields from `when` on the projector's thread while readers call its getters
  from theirs — so a reader can observe a half-applied batch — and a reader that wants to catch it up
  needs the state and the position as one observation. `published()` is that observation
- What a subclass writes is a state type, `initialState()`, `apply(state, event)` and `eventFilter()`.
  `beforeBatch`/`when`/`afterBatch`/`cancelBatch` are final: a batch is folded aside into `pending` and
  becomes visible only by replacing the published pair, so a cancelled batch republishes nothing and a
  batch matching none of our events leaves the position where it was — the projector read past events
  this read model does not hold, which says nothing about state it does not have
- **The state must never be mutated after `apply` returns it**, which is the whole basis of the
  guarantee: what a reader took is a value no later batch can alter under it. The cost is a copy per
  batch rather than per event, which is what makes it affordable; a model too large for even that wants
  a lock and a copy of the answer alone, not this class
- `initialState()` is called lazily rather than from the constructor, so a subclass may build it out of
  its own fields — a superclass constructor would run before those are assigned and hand the read model
  a state built from nulls
- Storage is `EPHEMERAL` and final. `PublishingReadModelTest` pins the batch lifecycle; the concurrency
  is not tested, because a passing race proves nothing — it follows from the publication being one
  volatile write of an immutable value

**`ReadModelResult<R>` — one type for "an answer and what it reflects":**
- `ReadModelResult(R data, EventReference upTo)` in `readmodels`, returned by
  `PublishingReadModel.published()` and by `SqlReadModelQuery`'s `queryListWithRef` /
  `querySingleWithRef`. It used to be two records for one concept — `PublishingReadModel.Published`
  and a `ReadModelResult` nested in `SqlReadModelQuery`, the general idea living in the SQL package —
  which is the kind of duplication that quietly becomes two diverging concepts
- **`upTo` is what the answer reflects; how it was arrived at is the producer's business, and the two
  producers differ in a way that matters.** `published()` reports the last event it actually folded, so
  it is exactly the position of the state handed back. `queryListWithRef` reports the newest event any
  *returned row* reflects, which is only a **lower bound** on how far the read model has been projected
  — later events may have touched other rows, or created rows the query did not select. Good enough to
  answer "is my write in this row", and **not** a base to seed from: a per-row reference cannot account
  for a row that does not exist yet, which is why `SeededReadModel` seeds from `loadBaseAt` or
  `published()` instead
- Compare it through `includes(write)`, never on `position()` — the same total-order rule as everywhere
  else — and never with `write.happenedBefore(upTo)`, which is strict and so misses the write that is
  the newest event the answer reflects
- The rename is source-breaking for anyone who imported `SqlReadModelQuery.ReadModelResult` or called
  `eventReference()`. A record cannot be aliased, so there is no deprecation path that keeps such code
  compiling; the type moved and the accessor is now `upTo()`

**Automations:**
- Implement `Automation<TODO_ITEM_TYPE, DOMAIN_EVENT_TYPE>` — the item type first, then the domain
  events it reads and raises. An automation writes the domain stream only; what it decides reaches the
  outside world through a publisher mapping the domain events it raised, so neither it nor its
  `AutomationContext<DOMAIN_EVENT_TYPE>` names the outbound events. Note the todo list it pairs with is
  declared the other way round, `TodoListReadModel<DOMAIN_EVENT_TYPE, TODO_ITEM_TYPE>`
- Paired with `TodoListReadModel` to identify work
- Process outstanding todo items by executing commands
- **Delivery is at least once, and the todo list is the queue.** Nothing else records outstanding work:
  an item is whatever the todo list projects out of the event history, so an item that was not handled
  is still there on the next round and after every restart, and an item is only "done" once the events
  it raised make the projection drop it. Two consequences worth designing around — an item is handled
  again whenever a crash lands between the append and the bookmark (give the raised events an
  idempotency key where that would be wrong), and **no state kept outside events survives**, so an
  automation that marks something done only in memory sees it come straight back
- **A failing item no longer stops anything by default.** Every failure used to be caught at the batch
  level and answered by setting the processor to `STOPPED`, which nothing but starting the bounded
  context again ever undid. So one poison item — or one ordinary `OptimisticLockingException`, the
  routine DCB outcome that `DCBModule` rethrows out of `context.execute()` — retired the automation for
  the life of the process, with its items sitting outstanding, one WARN line and no bounded-context
  event to say so. Failures are contained per item now, and what one costs is the automation's own
  decision through `Automation.onFailure`, returning an `AutomationFailureAction`:
  - **All three retry the item** — the framework has nothing to drop it from. They differ only in what
    happens to *the rest of the work* while it waits its turn again:

    | | this item | the items behind it |
    |---|---|---|
    | `RETRY_ITEM` | on the next batch | wait for it |
    | `CONTINUE_AND_RETRY_ITEM_LATER` | on a later batch | handled now, ahead of it |
    | `STOP_AUTOMATION` | after a restart | wait for a human |

  - `RETRY_ITEM`: the default. Abandons the rest of this batch, keeps the automation running, and the
    batch is attempted again from the front next round
  - `CONTINUE_AND_RETRY_ITEM_LATER`: **the only action that lets work overtake**, and so the only one
    that gives up the order `streamItems` defined. What to return when items are independent of each
    other — it is what keeps one poison item from holding up everything behind it. Named at length on
    purpose: it is chosen deliberately, never by accident. Note what it costs when a *shared* dependency
    is down rather than one item being poison: every item in the window is attempted and fails, so a
    round is `batchSize` failing calls against something already struggling, where the default makes one
  - `STOP_AUTOMATION`: the old behaviour, now opt-in and only where a human is meant to intervene
  - **The default never lets work overtake a failure**, and needs no classification of the cause to
    decide that. `streamItems` defines the order and the framework honours it, so abandoning that order
    the moment something goes wrong would be odd, and the framework cannot tell whether the items behind
    a failing one depend on it. Of the two ways to be wrong, holding up independent items is a stall
    that shows in `AutomationStatus` and clears when the cause is dealt with; overtaking dependent ones
    produces wrong results and reports nothing
  - **There is no inline retry, and an item is never handed to `handle` twice within one batch.** A
    failure worth retrying in milliseconds is almost always about the call the handler made rather than
    about the todo item, so it belongs inside `handle` where the code knows what it just attempted —
    and retrying one item three times is the wrong granularity for the failure it was meant to serve
    anyway, since a storage outage dooms every item in the window. What the framework does instead is
    back the whole batch off, which is what happens between batches regardless: **immediately** when the
    todo list has moved in the meantime — so an optimistic-locking conflict, where another writer did
    append, comes straight back — and after the poll interval when nothing changed, which is exactly
    when waiting is right
  - **What the default costs is a poison item at the head of the list holding up the rest**, for as long
    as it keeps failing — running, making no progress, `itemsFailed` climbing with nothing handled. The
    two ways out are the ordinary ones: `CONTINUE_AND_RETRY_ITEM_LATER` where the items are independent,
    or an `onFailure` that records the failure as an event the todo list projects, which moves the item
    out of the way for good
- **There is no dead-letter queue, and the durable substitute is an event.** Override `onFailure` and
  record the failure as a domain event through the context; the todo list projects it and defers or drops
  the item, and a read model over those same events is the dead-letter view. Retry-with-delay is the same
  mechanism — project attempt events and have `streamItems` withhold anything not yet due. Anything the
  framework held beside the todo list instead would be both lost at restart and unable to influence what
  `streamItems` offers next, which is the part that matters: a permanently skipped item still occupies a
  slot in every batch window, so only the todo list can actually unblock the queue
- **`Automation.batchSize()` decides how stale the todo list may be while a batch runs** (default 50).
  Within a batch the todo list does not move — it is projected by its own processor on its own thread, so
  events raised while handling an item reach it afterwards. Between batches the processor bookmarks the
  last event it produced and will not start the next batch until the todo list has been projected past
  it. So `batchSize(1)` gives every item a todo list accounting for everything the previous item raised,
  which is what to choose when handling one item can cancel or supersede the ones behind it; the cost is
  a projection round trip per item
- **A todo list may also anticipate its own projection**, which gets the same effect inside a batch:
  items are pulled one at a time and the next is only taken once the current one has been handled (an
  explicit iterator, not a `Stream` pipeline whose laziness nothing stated), so `streamItems` can withhold
  items the just-raised events will cancel. Only ever as a shortcut to a conclusion the projection reaches
  by itself — see the restart rule above. `streamItems` also owns ordering: items are handled in the order
  it returns them, and the framework neither re-orders nor verifies
- **A batch goes straight round again only when it filled its window *and* moved its bookmark.** Without a
  bookmark move the catch-up guard has nothing to hold the processor against, so it used to re-read the
  same window at full speed: an automation whose `handle` returns `Optional.empty()` — explicitly allowed,
  and what an automation with a purely external effect does — spun at ~40M invocations a second against
  50 items, hammering whatever it called. It now waits like an empty batch
- **How long it waits is `Automation.delayBeforeNextBatch(consecutiveFailedBatches, lastFailure)`**, asked
  only when the processor has already decided to wait. The default is the 10s poll interval while nothing
  is failing, and doubles from there up to 5 minutes while batches keep failing without handling anything
  — so a dependency that is down for an hour costs a handful of attempts instead of one per todo-list
  update. Overriding it trades load on whatever is down against how late recovery is noticed, since a
  backed-off automation sits out the current delay before finding out the dependency is back. A `null` or
  negative duration falls back to the default with a WARN, and a throw is contained the same way
- **The idle wait is `Automation.idlePollInterval()`**, which the default `delayBeforeNextBatch` returns for
  a batch that did not fail. It paces only what the todo list cannot see coming (a port asked in
  `streamItems` or `handle`, an item left on the list without an event) — new work wakes the automation on
  its todo list's bookmark move regardless — and every look re-runs `streamItems` and its port calls, so
  an automation whose list reads `Hour Has Passed` should choose an hour rather than inherit 10s. It is
  separate from the failure backoff, which still starts at `DEFAULT_POLL_INTERVAL`: a long idle interval
  must not delay noticing that a dependency recovered. `AutomationPacingTest` pins the split
- **A batch that failed and handled nothing is held for that delay whatever the todo list does**, which
  is the one place the bookmark-moved fast path is deliberately not honoured: a changed todo list says
  nothing about whether the dependency the handler needs has recovered, and releasing on it would tie the
  retry rate to the traffic feeding the list — a busy system would hammer whatever is down rather than
  back off from it. This needs its own wait (`backOff`, not `waitForWork`): bookmark moves arrive as a
  bare `notify()` on the processor's monitor, so a parked thread is woken by any of them however it came
  to be parked, and skipping the flag check alone left the automation released by the very notification it
  was meant to ignore. `backOff` loops to its deadline and only shutdown or a stop cuts it short
- **`AutomationStatus.consecutiveFailedBatches` is what makes a stall visible.** `itemsFailed` cannot: a
  healthy automation accumulates failures too. A number that keeps climbing means running, retrying and
  getting nowhere, and it resets the moment a batch handles anything
- **`AutomationFailed` hands that stall to the surrounding infrastructure**, emitted once per batch that
  failed and handled nothing — never per item, which is the automation's own business through `onFailure`
  and would turn an outage into a flood. A batch that handled even one item is progress and emits nothing,
  however many others failed in it. The rate is bounded by the backoff, and the event carries
  `consecutiveFailedBatches` so the consumer picks its own alerting threshold rather than the framework
  picking one. There is no matching "recovered" event: an automation that gets going again emits
  `AutomationProcessed` with a non-zero `eventsHandled`
- **A bookmark notification names a reader, and most of them are not ours.** Every bookmark placed on the
  domain stream is announced to every subscriber, so an automation hears about an application's own
  `Projector`, a migration tool or an operator's script bookmarking the same stream — readers named by
  whoever wrote them, under no obligation to look like a `ProcessorIdentification`. `bookmarkUpdated` used
  to `parse` the reader before comparing it, so every foreign one threw `IllegalArgumentException`. The
  event store contains a listener failure, so nothing broke: it logged at ERROR with a stack trace instead,
  once per bookmark placement per automation, for a notification that was never this automation's business.
  The reader is now compared as the string the projector actually wrote
  (`processorIdentification.toString()`), which is also the stricter match — a round trip through `parse`
  is not the identity for a read model whose `readmodelName()` carries a `/` or a `[`, and such an
  automation would have compared unequal to its own todo list and waited out every poll interval instead of
  waking on it. `AutomationForeignBookmarkTest` pins both halves
- **An automation whose todo list nobody on this instance projects is rejected at `build()`.** The
  automation waits on the bookmark of the projector filling its todo list, and that projector exists
  only where the list is registered `builder.readmodel(todoList).eventuallyConsistent()`. Registered
  alone, the automation waits on a bookmark nobody writes: no exception, no bounded-context event, one
  WARN line a cold start produces too. So `build()` checks each automation's `getTodoList()` against
  the eventually-consistent registrations, by `readmodelName()` and storage class — the two things
  that identify the bookmark — and fails naming every offending automation and the registration it
  lacks, as `rejectReadModelsWithoutAChosenMode` does for a read model without a mode. By name, not
  identity: a slice may construct the list it registers and the one it hands the automation
  separately. Only an `EPHEMERAL` or `LOCAL` todo list is checked: its bookmark id carries this
  instance's location, so nothing outside the process can write it and a missing registration is a
  proof. A `SHARED` todo list's bookmark is deployment-wide and its projector holds a lease of its
  own, so the instance running the automation need not be the one projecting the list, and for those
  the processor's runtime WARN stays the signal. The alternative — checking every storage class, on
  the rule that an automation deploys together with its todo list — loses because that rule cannot be
  imposed on a deployment. `AutomationTodoListRegistrationTest` pins the rejections, the name-based
  match and the shared exemption
- **A todo list may live in SQL, and then the projection and the automation can run apart.** One
  class extends `SqlReadModelProjector` and implements `TodoListReadModel`, its `streamItems` reading
  the table. It is registered `.eventuallyConsistent()` where the projection aspect runs, and handed to
  the automation where the automation aspect runs, where only `streamItems` is called — the shared
  exemption above is what lets that instance build. The automation wakes on the bookmark the other
  instance places, as it does on its own. It needs a database both instances reach, so `SHARED`
  storage; an in-memory H2 one serves only a deployment running every aspect in one process.
  `SqlTodoListAcrossAspectsTest` pins it with two instances on one storage and one database: every item
  handled once and in order, nothing projected on the automation's instance, and a later item picked up
  on the bookmark rather than the poll interval
- **An automation must be a named class, and its name must be unique** — as must a read model's, a
  translator's and a dispatcher's. See "Component names are bookmark keys" below for the shared rule; for
  an automation the same name additionally keys the metric tags and the `AutomationAdminCapability` id
- **…but it does not wait out that interval when the todo list has moved underneath it.** The bookmark
  notification was a bare `notify()`, so one arriving *while a batch was running* had nothing waiting to
  hear it and was lost; the processor then parked the full 10s over a todo list that had already changed.
  `monitoredBookmarkMoved` remembers it — set by `bookmarkUpdated`, cleared when a round reads the todo
  list, so it only ever means "changed since we looked". This is what keeps a bookmark-less batch from
  crawling: a backlog whose appends all de-duplicate on their idempotency key bookmarks nothing at all,
  and one poll per batch would put a 10s tax on every 50 items of it. A bookmark that has *not* moved
  still parks, so the anti-spin guarantee is untouched.
  `AutomationFailureRecoveryTest.aTodoListChangingDuringABatchIsNotWaitedOut` pins it, and fails by
  timeout without the flag
- `AutomationFailureRecoveryTest` pins all of this down: the default holds the order and keeps the
  automation running, `CONTINUE_AND_RETRY_ITEM_LATER` lets the items behind a failing one proceed, a
  transient failure is retried on the next batch and never twice within one, `STOP_AUTOMATION` does what
  it says, a no-event handler does not spin, and an item cancelling its successors under `batchSize(1)`
  really does prevent them being handled
- **The batch semantics live once, in `AutomationBatch`, used by both the processor and the published
  test harness.** The loop — explicit-iterator one-at-a-time pull, `onFailure` routing (a throwing or
  null-returning `onFailure` downgrades to `RETRY_ITEM`), `RETRY_ITEM` abandoning the batch,
  `lastProducedEvent` being the last *non-empty* reference, the streamed/handled/failed counters and
  `gotNowhere()` — was extracted out of `AutomationProcessor`'s private methods so that
  `sliceworkz-eventmodeling-testing`'s `AutomationTest` runs literally the same code a deployment runs,
  instead of a re-implementation that would drift. What stays in the processor is everything around the
  loop: the `AutomationRun` observation, bookmark read/placement, the catch-up guard, backoff, leadership, the bounded-context
  events. `AutomationBatchTest` pins the loop directly; the processor end to end stays pinned by
  `AutomationFailureRecoveryTest`
- **The catch-up guard waits for the todo list's projector to have *read* past what the batch produced,
  not to have handled it.** It compares against the projector's bookmark read position
  (`EventSource.findBookmark(reader)` → `Bookmark.readUpToOrReference()`, the eventstore's "readUpTo"),
  falling back to the last event handled for a bookmark that records none. The last event handled alone
  never reaches an event of a type the todo list does not read — an audit event, a notification, anything
  the handler raises last that is not about the item — so the automation used to sit out its poll interval
  after every such batch. A projector moves its read position after a run that handled nothing at most
  once per the eventstore's idle bookmark interval (2s by default), so `ProjectorProcessor` parks no longer
  than `Projector.deferredReadUpToDueIn()` when a move is held back (`parkingTime`), instead of the full poll
  interval: that bounds the wait to the interval rather than to the next append.
  `AutomationCatchUpOnReadPositionTest` pins it, and fails by timeout without it
- **An automation's own bookmark carries a read position too.** Its reference is the last event it
  produced — what the catch-up guard holds the next round against, and unchanged — so on its own it stays
  behind every event that gives the automation no work, and the dashboard showed an idle automation
  lagging until an event it had work for arrived. A round that *drained* the todo list (read it to the end,
  nothing failed, nothing cut it short) has seen the stream as far as the todo list's projector had read it
  when the round started, so `placeBookmark` records the later of that and what it produced as `readUpTo`.
  A round that left work behind records only what it produced, so a stalled automation shows its lag. A
  round that produced nothing moves only the read position, and at most once per the eventstore
  projector's idle bookmark interval (`IDLE_BOOKMARK_INTERVAL_MS`, 2s), for the same reason the projector
  throttles it: an automation goes round on every move of its todo list's bookmark, and each placement is
  a write; a move held back shortens the next wait so it is written when due. An automation that has never
  produced anything has no bookmark. `AutomationCatchUpOnReadPositionTest.anIdleAutomationHasSeenAsFarAsItsTodoListHasRead`
  pins it
- **An automation that begins working waits for its todo list to reach the stream head of that moment.**
  Started, restarted or promoted to leader, it reads `head()` once and runs no round until the todo
  list's projector has read up to it (`AutomationProcessor.catchUpBarrier`, compared on stored events
  since a head names a whole stored event). The guard on its own bookmark only holds a round back until
  the todo list has seen what *this automation* produced, and an `EPHEMERAL` todo list is rebuilt from
  the beginning at every start, bookmarking every batch of its catch-up: without the barrier the
  automation worked the list as it stood part-way, and an item resolved later in the history by anyone
  else was handled anyway — an external call made for nothing, which no command re-check undoes. A
  durable todo list catching up after downtime is the same shape, smaller. The barrier is taken once per
  start and dropped once reached, so from there on the todo list lags only as it always may. The
  alternative — waiting for the todo list processor's own "initial projection done" — loses because it
  covers only the in-memory case and only this instance's projector, where the head covers every storage
  class and a todo list projected elsewhere. `AutomationDuringStartupTest` pins it
- **The catch-up guard compares the total `(tx, position, index)` order**, through
  `EventReference.happenedAfter` in `AutomationProcessor.hasCaughtUp`, not `position()` alone. The two are
  genuinely different orders — a position is a `bigserial` and a transaction id an `xid8`, assigned
  independently, so an event can hold a lower position and a higher transaction than one that committed
  before it — and comparing positions reported the projector as caught up while it was not, re-reading a
  todo list that still held items already handled. `AutomationCatchUpOrderingTest` pins it, including the
  inclusive boundary (the event we produced counts as projected) and the `index` tiebreak upcasting produces
- **`ProvidedEventCapability.event(...)` takes an idempotency key**, so an automation raising events
  directly has the dedup lever a command already had through `CommandResult.idempotencyKey`. There are
  two forms: `event(data)`, and `event(EphemeralEvent)` for an event with tags or a key —
  `event(EphemeralEvent.of(data, tags).withIdempotencyKey(key))`, the value the eventstore appends. The
  alternative — an overload per combination of tags and key — loses because it says in four signatures
  what the eventstore already says in one value. The key is
  scoped to the stream, and a repeat is silently ignored by storage — which surfaces as `Optional.empty()`,
  the same value as "not appended", the two being deliberately not distinguished (for an automation the
  work is done either way, and the todo list drops the item once the original event is projected). Derive
  the key from the todo item, never from the attempt, or every replay gets a fresh key and dedups nothing.
  Both forms are on the shared capability, so translators get them too. `ProvidedEventIdempotencyTest`
  covers it per backend plus end to end through an automation handed the same item twice
- **A stopped automation is visible and restartable, through `AutomationAdminCapability` on the bounded
  context.** `automations()` returns an `AutomationStatus` each — id, class, running, items failed,
  `lastFailure`, and `stoppedBy` (kept apart from `lastFailure`, because a running automation has usually
  survived failures and the one an operator wants is the one that stopped it). `restartAutomation(id)`
  puts a stopped one back, returning `false` if it was already running and throwing `IllegalArgumentException`
  naming the registered ids if there is no such automation. Two things to know: the item that stopped it is
  still at the head of the todo list, so restarting without fixing the cause handles it again and stops
  again; and this addresses **the instance it is called on**, since every instance runs its own processors
  — the remote channel is the management stream, see "Management" below, and it ends up calling exactly
  this method on the instances it names
- **An operator can also stop a running automation, through `stopAutomation(id)`** — for the maintenance
  window of whatever it calls, or to take one instance out of the work. It parks after the item in hand,
  is announced as `AutomationStopped` with reason `OPERATOR` and no failure, handles nothing until
  `restartAutomation`, and **hands its lease back**: an operator stop sets the same "stopped on its own
  account" flag a `STOP_AUTOMATION` self-stop does (`stoppedItself`), so the elector releases the lease
  and another instance takes the todo list over. The alternative — plain `stop()` on the processor —
  loses because the elector keeps renewing a lifecycle-stopped leader's lease, and the automation runs
  nowhere in the deployment, silently. Stopping it everywhere is stopping it on every instance.
  `OperatorStopTest` pins all of it, including the hand-over
- **`AutomationStarted` / `AutomationStopped` are the pair to fold to answer "is it running"**, the later
  of the two winning. `AutomationStarted` carries an `AutomationStartReason` (`BOUNDED_CONTEXT_START` or
  `RESTART`) and is emitted on the ordinary path too, so the running automations are announced from startup
  rather than from whenever each first has work — an automation with an empty todo list would otherwise say
  nothing at all and be indistinguishable from one that is not deployed. The two are deliberately **not**
  symmetric at shutdown: an automation going down with its context raises no `AutomationStopped`, because
  `BoundedContextStopping` already says so for all of them at once, which leaves `AutomationStopped`
  meaning the one state worth alerting on — down while its context is up
- **`AutomationStatus.itemsFailed` is counted by the processor itself**, deliberately, and not derived
  from what the observer is told: the default observer is `NOOP`, so serving an operator's view from
  observations would have made it depend on whether anyone wired up monitoring. `AutomationAdminTest`
  catches that (it asserts the count with no observer configured)
- **A second instance no longer duplicates every item: automations run on the single elected leader.**
  See "Leader election" below for the mechanism, its configuration, and its honest limits
- **One partition of an automation is sequential, and parallelism is realized across partitions:
  `Automation.partitions()`** (default 1; a power of two up to `Partition.MAX_COUNT`, 64). More than one
  runs a processor per `Partition`, each named `<automation>~<index>of<count>` — so its own bookmark, its
  own lease, its own thread — taking the items whose key falls in it: the todo item implements
  `PartitionedTodoItem.partitionKey()`, the partition is the first four bytes of the key's SHA-256 modulo
  the count (`Partition.indexOf`; wire format, pinned by `PartitionTest`), and
  `TodoListReadModel.streamItems(Limit, Partition)` reads the list whole and keeps the partition's items
  by default (a SQL todo list may select at the source, admitting exactly what `Partition.contains`
  admits). Order holds per key and nowhere else, and `handle`, `onFailure` and `streamItems` are called
  from several threads at once. Count 1 keeps the automation's own name, bookmark and lease. The
  alternatives lose: a dynamic assignment of keys to processors (a coordinator, a rebalance protocol)
  costs a protocol the lease election already is; several automation classes over disjoint todo lists
  remain for splits along other lines than an item's key
  - **Powers of two**, so the partition of a key under `2n` is its partition under `n` or that plus `n`:
    doubling splits every partition and mixes none
  - **`build()` refuses** a count that is no power of two in range, and a count above one whose todo item
    type, read off the automation's or the todo list's declaration (`TypeArguments`), can never name a key:
    a record, enum or final class not implementing `PartitionedTodoItem`, or a sealed hierarchy with such a
    type in it (`rejectAutomationsThatCannotBePartitioned`, every offender named at once). An open type
    passes, and an item without a key then fails its partition's batch with `IllegalStateException`
  - **Changing the count is a change of layout, and two layouts must never run at once**: an instance on
    the old count and one on the new hold different leases for the same items and both handle them. The
    procedure is to stop the automation everywhere (every instance down, or `StopAutomation` on every
    instance and no old instance starting again — a stop by instruction is not remembered across a
    restart), deploy the new count everywhere, start. Nothing has to be migrated: an automation's bookmark
    is only what it last produced, and a partition starting waits for its todo list to reach the stream
    head (the catch-up barrier), so it sees what the old layout resolved as resolved. The old layout's
    automation bookmarks may be removed afterwards; the **todo list's** bookmark must not be — a durable
    todo list without one replays. A rolling deploy that keeps the count is safe
  - **Another layout running is reported, not prevented**: `AutomationLayoutWatch` (one virtual thread per
    automation module, every minute, `-Dsliceworkz.eventmodeling.automation.layout.watch.ms`) reads
    `EventStorage.getLeases()`, and a live lease (heartbeat plus ttl reaching the newest heartbeat the
    storage reports, the storage's clock) of one of its automations under another count is
    `AutomationLayoutConflictDetected` (again when the set changes), `AutomationLayoutConflictResolved`
    once gone, `AutomationStatus.conflictingLayouts` on every partition, and the `automations` health
    check `DEGRADED`. It stops nothing: it cannot tell which layout is meant. A storage without leases
    elects nobody, and the watch stops looking
  - **Operating**: `AutomationStatus` per partition (`partition`, `partitions`; the eight-argument
    constructor and a status read without them are the whole); `stopAutomation`/`restartAutomation`
    take a partition's id or the automation's name for all its partitions, as the management
    instructions do since they call the same methods; every per-processor event carries the partition's
    id. Each partition is its own leader-only processor, so the election spreads them over the instances
    like any other, all of an instance's leases renewed in one `requestLeases` call
  - **In tests**, `AutomationTest` runs a batch of every partition per round, in index order, and
    `whenBatchRunsInPartition(i)` one alone. `PartitionedAutomationTest` pins the processors, the order
    per key, the parallelism, failures held to their partition, the operator surface, two instances
    sharing the partitions, count changes up and down with every instance stopped, the layout watch and
    the build rejections; `PartitionedAutomationHarnessTest` the harness; `PartitionTest` and
    `TodoListPartitionTest` in the api module the value and the default read. The `Automation` interface
    javadoc carries the user-facing version of this, and `docs/design/partitioned-automations.md` the
    reasoning and the rejected alternatives

### Management — instructions from an operator, through the store

**The admin capabilities are local, and the management stream is how an operator reaches them from
outside the process.** `BoundedContextBuilder.management(EventStream<ManagementInstruction>)`
subscribes a context to a stream of `ManagementInstruction`s (api module,
`org.sliceworkz.eventmodeling.management`; `ManagementInstruction.STREAM` is the stream id both sides
agree on). An operator — the dashboard, a script — appends one; every subscribed instance reads it;
the ones its `Target` names apply it through their own admin capability and answer with a
`BoundedContextEvent.InstructionHandled` through the ordinary listener, so the answer lands next to
everything else the instance reports, tagged with the instruction's correlation id and actor on the
answering instance's own tags. The others say nothing. The mirror image of the monitoring listener:
that is how a context reports to a store, this is how a store tells it what to do, and it reuses the
one thing every instance can already reach. The alternative — an HTTP endpoint per instance — loses
because the framework has no network and no discovery, and the dashboard would need both.

- **The instructions**: `StopAutomation`/`StartAutomation` (the automation id),
  `StopProcessor`/`StartProcessor` (a `ProcessorKind` and name), `StopBoundedContext`/
  `StartBoundedContext`, and `ReportStatus`, answered with an `InstanceStatusReported` carrying the
  same `AutomationStatus`/`ProcessorStatus` lists the capabilities return locally. Every one carries a
  `Target(boundedContext, logical, physical, process)` where null means any: the whole deployment, one
  context, one deployed copy (the logical/physical pair a dashboard shows), or one JVM run
- **Answered, always, with one of four outcomes** — `APPLIED`, `NO_CHANGE` (already stopped, already
  running, already started), `REJECTED` (a name this instance does not have; the detail names what it
  has — not an error, since a context-wide target reaches instances deploying different slices) or
  `FAILED` (applying it threw; contained, so one bad instruction never ends the subscription). Answered
  even for `NO_CHANGE`, because the absence of an answer is the one signal that an instruction did
  not land
- **Read from the head at `start()`, never bookmarked.** Instructions are things an operator did, not
  standing rules; a process coming up must not replay all of them and stop things on the strength of
  last week's decisions. The cost is stated on the type: an instruction issued while an instance is
  down is not seen by it, which the missing answer says. The alternative — a bookmark per instance —
  loses twice: the process id is minted per JVM run so a fresh process is a new reader anyway, and an
  instruction meant for a moment that has passed is worse applied late than not at all
- **Applied one at a time, in stream order, on a thread of the module's own.** The store serialises
  deliveries to a subscriber, so the projector never races itself, but starting a context blocks on
  its ephemeral read models and that is not a wait to impose on the store's notification machinery
- **A stop is reported, and says whether it can be undone.** `stop()` emits `BoundedContextStopping` and
  `BoundedContextStopped` with `restartable = true`, `terminate()` the same pair with `false`; a later
  `start()` announces itself with `BoundedContextStarting` as ever. Without the pair a context stopped by
  instruction read as running to every reader of the monitoring stream, the `InstructionHandled` answer
  being the only trace. The flag rather than events of their own, because the shutdown asymmetry every
  processor event keeps ("`BoundedContextStopping` already says it for everything at once") holds for both
  ways down, and because a reader that predates the flag still learns the context stopped, where an unknown
  event type would fail its typed read of the stream outright. It reads `false` on an event stored before
  it existed (`@JsonSetter(nulls = AS_EMPTY)`), which is what such an event meant; the four-argument
  constructors build a termination. The heartbeat keeps beating through a `restartable` stop, and the
  dashboard shows the context stopped while its process stays current. `BoundedContextStopEventsTest` pins it
- **Survives `stop()`, ends at `terminate()`**, which closes the stream — a stopped context that
  stopped listening could never be told to start again, which is why the builder asks for a stream of
  the context's own (`ManagementModule` in the impl module)
- **Whoever can append to the stream controls the processors.** Nothing authenticates an instruction
  beyond the store having accepted it; protect the store and whatever appends to it as you would a
  shell on the instance. Every instruction carries the tracing tags of whoever appended it, so the
  stream is also the record of who did what
- `ManagementInstructionTest` pins it end to end with two instances on one storage: an instruction
  reaches only the instance it names (per backend) and the answer carries the correlation id, actor
  and answering instance; a context-wide target reaches every instance; an instruction from before
  the context started is not replayed; unknown names are rejected naming the known ones; a running
  automation started again answers `NO_CHANGE`; processors and the whole context stop and start by
  instruction; `ReportStatus` answers with the local statuses; and the new event shapes survive a
  monitoring stream round trip

### Health — what a probe asks of an instance

**`HealthCapability`, filed on `OperationsCapabilities`, answers how a bounded context is doing on the
instance it is called on.** `state()` is the lifecycle, read locally (`BoundedContextState`: `BUILT`,
`STARTING`, `RUNNING`, `STOPPED`, `TERMINATED`); `health()` / `health(Duration)` a `BoundedContextHealth`:
the event storage's own report (`EventStorage.health`, see the eventstore's "Health") beside the checks
only the framework can make, in the eventstore's `HealthCheck`/`HealthStatus` vocabulary so an endpoint
renders one shape, and a `status()` derived as the worst of both. `HealthReporter` (impl, `module.health`)
assembles it.

- **`STARTING` is a state of its own.** `start()` marks the context started before it blocks on the
  in-memory read models' first projection, which on a long history is minutes; `RUNNING` is set when it
  returns, unless a `stop()`/`terminate()` came in meanwhile. `stop()`/`terminate()` treat `STARTING` as
  started. A readiness probe waits for `RUNNING`; a startup probe is the same question with a longer
  patience. While `STARTING`, `inMemoryReadModels` names the read models still projecting
- **`startInBackground()` returns into `STARTING`, so a process can answer its probes during it.**
  `BoundedContextImpl` splits a start in two: `beginStart` (the transition, the announcement, every
  slice's wiring, the election round, every processor running, the management subscription) and
  `finishStart` (the wait, then `RUNNING` and `BoundedContextStarted`). `start()` runs both on the
  caller's thread; `startInBackground()` runs the second on a virtual thread and hands back a future
  completed when the start is over. The pattern it is for: build every context, start them in the
  background, open the HTTP server with its probes, and let readiness follow `RUNNING` — the routes are
  all registered before the server starts, so nothing touches a live router. The alternative — the
  actuator on a management port of its own, started first — loses on the second port every deployment
  then has to expose and configure; the other alternative — adding routes to a running Javalin through
  `unsafe` — races the requests already being matched (`ConcurrentModificationException` in its
  `PathMatcher`, measured) on an API Javalin documents as unsafe. A start already under way is joined by
  a second `start()`/`startInBackground()` rather than begun again; a `stop()` or `terminate()` during
  the wait ends it (the wait is sliced and asks `isStillStarting`, with a generation so a stop and a new
  start meanwhile leave the new one alone), and a start cut short emits no `BoundedContextStarted`.
  **What may run during it**: everything the context runs itself — commands, policies, publishers read
  live models, and an automation waits for its todo list to reach the stream head (see Automations) —
  but an eventually consistent read model read from outside, by a request or through a port, is partial
  until `RUNNING`, so an edge serving one answers 503 until then. `LifecycleCapability.startInBackground`
  defaults to a foreground `start()` and a completed future, since the modules implement the interface
  too. `BackgroundStartTest` pins it, `AutomationDuringStartupTest` the automation during it
- **The checks**, each present only where it applies (constants on `BoundedContextHealth`):
  `lifecycle` (`DOWN` unless `RUNNING`), `inMemoryReadModels` (`DEGRADED` while a context that stopped
  waiting at the startup timeout still has some catching up), one per processor kind deployed here
  (`readModels`, `inboundReadModels`, `outboundReadModels`, `automations`, `translators`, `dispatchers`,
  `publishers`, `policies`), `processorLag`,
  `leadership` and `monitoringListener` (only with a listener)
- **The processor kinds share one rule, judged only while `RUNNING`**: retired on a failure (`stoppedBy`)
  and retrying (consecutive failed runs or batches) are `DEGRADED` and named in the message; stopped by
  an operator is counted and `UP` — it was asked for, and alerting on it pages whoever asked
- **`processorLag` is the age of the oldest unread event**, per projector-driven processor running here
  (running, and leading where leader-only — a standby's shared bookmark is the leader's to keep): the
  first stored event after its bookmark's read position, against this instance's clock, `DEGRADED`
  beyond the builder's `processorLagTolerance` (default 1 minute), naming the ones behind in its `components` detail. Raw SPI reads — one head per stream,
  one bookmark per processor, one event for a processor that is behind — so a poison event is not a lag.
  The alternative — counting events past the bookmark, as the dashboard does — loses for a probe: a
  capped count says nothing about time, which is what a tolerance is set in. Automations are not
  measured: their bookmark moves only when they produce, and their todo list's projector, which is
  measured, is their input
- **`leadership`** reports leases contended and held, and is `DEGRADED` once the storage has left lease
  requests unanswered for longer than the ttl (`LeaderElector.leadership()`, read without the
  election's lock); a lease-less storage is `UP` with a message saying a second instance would duplicate
  work
- **Bounded like the storage's report, never thrown, never observed or cached.** The lag measurement is
  started first on a virtual thread, the storage's report (which bounds itself) is asked next, and the
  lag is waited on for what is left of the one timeout, answering `UNKNOWN` when it runs out. A
  measurement still in flight is waited on again, never joined by a second, so a storage that stopped
  answering is asked once. A terminated context answers `TERMINATED` with the storage's report
- **What a status means is the caller's decision**, as in the eventstore: `DEGRADED` serves while
  something it relies on does not work, and a restart fixes none of it. A liveness probe has rarely a
  reason to look here at all
- `BoundedContextHealthTest` pins every check end to end — the lifecycle states including `STARTING`, a
  retired, a retrying and an operator-stopped projector, lag beyond the tolerance and its recovery, a
  failing listener, and a storage that stops answering costing the timeout and one measurement;
  `CapabilitySurfaceTest`/`CapabilityAudienceTest` that health is the operator's and not the application's

### Leader election — one instance per leader-only processor

**Every leader-only processor — an automation, a SHARED read model's projector, a translator, a
dispatcher — runs on exactly one instance of the deployment**, elected by holding a lease in the event
storage (the eventstore's `requestLease`/`releaseLease` SPI; see that repository's CLAUDE.md for the
lease semantics themselves). `LeaderElector`, one per bounded context on its own virtual thread, renews
every lease each heartbeat and flips `ProcessorInstanceMode` (`LEADER`/`STANDBY`) on the processors.

- **One lease per processor, named by its `ProcessorIdentification`** — the same string that keys its
  bookmark, so each lease guards exactly that bookmark's writer. An instance contends only for the
  elements it has deployed: a deployment that puts automation X on one instance and automation Y on
  another has each instance win the leases nobody else wants, where a single per-context lease would
  strand every processor the winning instance does not carry. `EPHEMERAL`/`LOCAL` read models are
  `RUNNING_ON_ALL_INSTANCES` and untouched by any of this — `start()`'s wait on ephemeral projections
  is unchanged
- **Election is never on the processing path.** Leadership is a `volatile` field the processors read at
  the top of every loop pass — the check that always existed, now actually flipped. No batch,
  projection or event query ever waits for a lease call; a leader processes continuously across
  renewals, so election adds zero read-model lag. On Postgres the lease tables sit outside the event
  log: no lock an event query or append takes, no interaction with the `pg_snapshot_xmin` barrier
- **Configuration on the builder**: `.leadershipPriority(long)` (default 0) and
  `.leadershipIntervals(heartbeat, ttl)` (defaults 5s/20s, `ttl >= 2×heartbeat` enforced). A live
  contender with a **strictly higher** priority makes the current leader finish its batch, park, and
  hand the lease over one heartbeat later — the fail-back path when a preferred instance returns.
  Who wins among equal priorities is `.leadershipDistribution(...)`, below
- **Leases spread over the instances by rendezvous hashing on the priority**
  (`LeadershipDistribution.BALANCED`, the default). Each lease is requested with the configured
  priority in the high 32 bits and `LeaderElector.weight(identity, lease name)` — 32 bits of
  SHA-256 — in the low 32, so through the storage's own step-down the heaviest live contender wins
  each lease: about 1/N per instance, nothing moves while the membership stays the same, and a
  change moves only the leases whose winner changed. No SPI change: the priority is per lease
  request. Read `docs/design/leader-election.md` before changing any of it; it holds the reasoning,
  the costs per event and the rejected alternatives. The rules:
  - **The identity is `logical/physical`**, stable across restarts, so an instance restarting under
    its name wins back exactly what it had and the survivors keep theirs. An instance with the
    `default` physical name has nothing stable and uses its process id (logged). The lease
    **owner** stays the per-elector random token: the owner says who holds a lease, the weight who
    should
  - **A configured priority must fit an `int`** under `BALANCED` (`build()` refuses one that does
    not), since it sits above the weight in one long
  - **After a yield the weight is withheld** (`LeaseState.weightWithheld`) until the instance holds
    the lease again, or it would step the healthy instance down each ttl and fail again
  - **`.leadershipStartupHoldBack(Duration)`, default zero**: for that long after `start()` a won
    lease is held and renewed but its processor not promoted, so a heavier peer starting meanwhile
    is handed it before anything ran (the step-down of a lease nobody was told about releases at
    once). Off by default because it delays every start, a single instance's included
  - `LeadershipDistribution.FIRST_COME` keeps every lease with whoever asked first; equal
    priorities then never preempt. `LeaderElectionTest` runs first-come, since its scenarios are
    written around "the first-started instance leads"; `BalancedLeaderElectionTest` pins the
    balanced half: the predicted split (per backend), nothing moving afterwards, the restart under
    the same name, the hold-back with its control, the configured priority winning, the yield not
    taken back, the priority range and the evenness of the weights
- **The safety rule is demote-before-takeover.** Expiry is judged on the storage's clock only; the
  elector measures durations on its own clock only. A leadership that cannot be *confirmed* is given up
  at `ttl - heartbeat` since the last successful renewal, while a challenger acquires no earlier than
  `ttl` — so on a crash, work pauses for up to the ttl (nothing is lost: it all sits in the event store
  and todo lists) rather than ever running twice. `start()` runs one synchronous election round before
  the processors' first pass; `stop()`/`terminate()` release the held leases so a standby takes over
  promptly instead of waiting out the ttl
- **That deadline owes the storage nothing, because a call that never answers is exactly the failure it
  exists for.** Demoting is local — a flag and a `volatile` field on the processor — so nothing about it
  may wait on a lease call, and three things keep it that way:
  - **The deadline is judged before each lease's request, not only after one failed.** Judged in the
    failure handler alone it inherits the storage's own pace: against an unreachable database every
    request blocks for the pool's connection timeout, typically tens of seconds and well past the ttl,
    and one hanging on a silently dead socket never fails at all — so the leadership is held on past the
    moment a challenger may take the lease, by the very failure the rule is for
  - **Every storage call is bounded, and a round as a whole.** The calls run on virtual threads of the
    elector's own, waited on for at most half a heartbeat per round, and rounds are spaced from the
    *start* of the previous one — so a round ends within a heartbeat whatever the storage does, and the
    next one re-judges every deadline at the granularity the rule already assumes. Unbounded, the
    requests are made one lease at a time on the elector's thread, so lease 2's deadline is judged only
    after lease 1 has timed out: N leases, N connection timeouts, and a demotion arbitrarily far past
    the takeover. It also keeps `terminate()` — which runs from a JVM shutdown hook — from waiting out a
    storage that has stopped answering
  - **A round asks every lease it contends for in one batch** (the eventstore's `requestLeases`), one
    storage call and one connection per round whatever the number of leases, so an instance leading
    many processors — every partition of a partitioned automation — does not drain a pool with a call
    per lease each heartbeat; a lease whose earlier request is still in flight is left out of the batch,
    and a batch that fails fails every lease in it. `LeaderElectionTest.testEveryLeaseIsRequestedInOneBatchPerRound`
    pins it
  - **A round issues its requests first and waits for the answers after**, so the requests run at once
    and each gets the whole budget. Waited on one after the other, the leases at the end of the list got
    only what the ones before them left, which against a storage tens of milliseconds away (another
    region) was nothing: their answers came a round late, dated two heartbeats back, and the deadline of
    `ttl - heartbeat` demoted and re-elected them every other round (`RENEWAL_FAILED` then
    `LeadershipAcquired` in the same second) although the storage answered every request
  - **A request that outlives its budget stays in flight rather than being re-issued**, so a stalled
    storage costs one outstanding call per lease rather than one per heartbeat. An answer is dated from
    when its request was *issued*, never from when it came back — the storage stamped the heartbeat
    somewhere in between and only the earlier bound is safe to call a confirmation — and one arriving
    after the local deadline is dropped, since the lease it reports may since have expired and been taken.
    An answer that came in since the last round is read *before* the deadline is judged (it may be the
    very confirmation asked for), and a fresh request goes out in that same round — a contender's too,
    so the round that promotes a lease on a late answer also renews it. Left to the round's second pass,
    the winning answer promoted the processor with a confirmation a heartbeat old and no renewal went
    out, so the next round judged a confirmation two heartbeats old and demoted the new leader, which
    won the lease straight back: a spurious hand-over for every lease won against a storage slower
    than the budget. Not for a processor that stopped itself or an instance standing out after a
    yield, which do not contend that round. The heartbeat thread spaces its rounds from the start of
    the last one *whoever ran it*, `start()`'s synchronous round included, or the first heartbeat round
    comes a budget late and reads what `start()` left in flight dated a heartbeat and a half back.
    `LeaderElectionTest.testLeasesAnsweredWithinTheirTtlButSlowerThanTheBudgetSplitStayHeld` pins it
    against a storage that answers every request a little slower than the budget allows one at a time,
    and `testALeaseWonOnAnAnswerSlowerThanTheBudgetIsNotDemotedOnTheNextRound` against one slower than
    the whole budget, for the leases it wins
  - The alternative — leaving the bound to the storage, by asking a deployment to configure its pool's
    connection and socket timeouts below the ttl — loses because the ttl is this builder's setting and
    the timeouts are the application's, with nothing keeping the two in step, and because a read on a
    dead connection is bounded by neither.
    `LeaderElectionTest.testALeaderWhoseLeaseRequestsStallGivesUpItsLeadershipAnyway` and
    `testAStalledLeaseDoesNotPostponeTheDemotionOfTheOnesBehindIt` pin both halves against a storage
    whose `requestLease` never returns, and fail by timeout without them
- **A processor that stops itself hands its lease back.** A projector retired by a permanent projection
  failure and an automation stopped through `STOP_AUTOMATION` set themselves `STOPPED` while their context — and
  its elector — keep running, and the elector used to renew their leases unconditionally: the stopped
  processor held its lease for the life of the process, so the read model was not projected, the
  outbound stream not dispatched or the automation not run *anywhere in the deployment*, on one WARN
  line. The elector now consults `Processor.stoppedItself()` each round: a self-stopped leader is
  demoted, its lease released (`LeadershipReleased`, reason `PROCESSOR_STOPPED`) and no longer contended
  for — not even as a contender, so a self-stopped high-priority instance does not step a healthy
  leader down — until the processor is started again, which puts this instance back in the race on the
  next heartbeat. That is why restarting a self-stopped automation resumes via re-election (within a
  heartbeat when nobody took over) rather than instantly. The check is deliberately *stopped itself*,
  not *is stopped*: every processor is lifecycle-`STOPPED` during the elector's synchronous first round
  at `start()`, which must still elect a leader before any processor's first pass.
  `LeaderElectionTest.testASelfStoppedAutomationHandsItsLeaseToAHealthyInstance` and its projector twin
  pin both paths, and fail by timeout without the release
- **Promotion re-seeds a projector.** The `Projector` holds its cursor in memory, so after a spell as
  standby that cursor describes where *this instance* stopped reading while the old leader projected
  on. `ProjectorProcessor` rebuilds its projector on every STANDBY→LEADER transition, re-running the
  resume logic — the shared bookmark, or `SelfBookmarkingProjection.resumeFrom()` for a self-bookmarking
  read model. `AutomationProcessor` needs nothing: it re-reads both bookmarks every round.
  `LeaderElectionTest.testPromotedProjectorResumesFromTheSharedPositionNotItsStaleCursor` fails without
  the re-seed
- **The lease owner identifies the elector, not the JVM.** `Instance.process()` is computed once per
  process, so two bounded-context instances in one JVM (a test, or deliberate co-location) would share
  an owner id and each mistake the other's lease for its own — both leaders. The elector suffixes a
  random token per construction; fail-back rides on priority, never on owner identity, so a fresh owner
  per elector costs nothing
- **A storage without lease support falls back to the old behaviour**: every leader-only processor is
  promoted on this instance, with one WARN that a second instance would duplicate work. A third-party
  `EventStorage` predating leases keeps working unchanged; the in-memory storages implement leases, so
  a single process wins everything trivially rather than falling back
- **Observability**: `LeadershipAcquired`/`LeadershipReleased` (`BoundedContextEvent`s, per processor;
  reasons `STEPPED_DOWN`, `LOST`, `RENEWAL_FAILED`, `STOPPED`, `PROCESSOR_STOPPED`,
  `PROCESSOR_FAILING` — the last being the yield of a leader that keeps failing transiently, see the
  projection-failure section above). Deliberately not
  emitted at shutdown —
  `BoundedContextStopping` already says it for everything at once, the same asymmetry
  `AutomationStopped` keeps. `AutomationStatus` gained `leader`: `running` says the automation would
  process if elected, `leader` says it actually is on this instance; `restartAutomation` on a standby
  restarts it to standing by, not to work
- **What leader election deliberately does not promise: exactly-once through a failover.** A leader
  paused beyond its ttl (GC, VM freeze) can finish a batch it had already started while the new leader
  begins — a bounded overlap no lease can prevent. What contains it is what already existed: idempotency
  keys on automation-raised events (derive them from the todo item), `updateOnce`/`insertOnce` in SQL
  read models, and DCB conflicts
- **For a SHARED SQL read model, the fencing token now makes half of that overlap fail hard instead of
  relying on idempotency.** Promotion hands the lease's token down the chain —
  `Processor.instanceMode(mode, fencingToken)`, `SelfBookmarkingProjection.fencedBy(long)` (a volatile
  store only; it may be called from the elector's thread) — and `SqlReadModelProjector` stores it in its
  bookmark row, in the same transaction as the rows. Two moments enforce it:
  - **`resumeFrom()` raises the stored token *before* reading the resume position.** Fence first, read
    second: from the moment the new leader knows where to resume, the old one can no longer move that
    position underneath it — without the bump, the whole first catch-up would still be open to a zombie
    commit
  - **Every batch's bookmark write compares tokens inside the batch transaction.** A superseded leader
    finds a newer token stored and its commit fails whole with `StaleLeadershipException` — the rows
    roll back with the refused bookmark, its projector retires itself, and the elector releases the
    lease it wrongly believed it held. Not worth retrying on that instance: the stored token only grows
  - **What remains at-least-once is the other half**: a zombie batch that commits *before* the new
    leader is promoted, which no bookmark-side check can reject — so the idempotency advice above
    stands. A token of 0 (the lease-less fallback, an `EPHEMERAL` read model) leaves writes unfenced,
    exactly as before the token existed
  - The bookmark table gains `fencing_token BIGINT NOT NULL DEFAULT 0`; a table from before the column
    existed is upgraded in place on first use (probe, then `ALTER TABLE ADD COLUMN` — no migration to
    run by hand). `SqlReadModelFencingTest` pins the guard against the database alone — rejection,
    rollback, the promotion-time bump, the same-token replay, the in-place upgrade — and
    `SqlReadModelFencingHandOffTest` pins the hand-off end to end through a bounded context, because a
    token that never reaches the row guards nothing and fails no test on its own
- `LeaderElectionTest` pins it end to end with two instances in one JVM: only the elected leader
  handles todo items (per backend), failover hands work over without loss or duplication, a
  higher-priority instance regains leadership through the step-down protocol, a re-promoted projector
  resumes from the durable position instead of its stale cursor, and a lease-less storage falls back
  loudly. The lease semantics themselves are pinned per backend by the eventstore's `LeaseTest`

**Translators:**
- Implement `Translator<INBOUND_EVENT_TYPE, DOMAIN_EVENT_TYPE>`: `eventFilter()` over the inbound stream
  and `translate(...)` — a filter, since it is read forward from a bookmark (see "A component declares
  a query only where it can use one" below)
- Convert external events to domain events
- `translate(Event<I>, TranslatorContext)` is handed the inbound `Event`, not its payload — the one-`when`
  rule every component follows, and what a translator needs to key what it raises from
  `event.reference().id()` and to read the flow with `Tracing.readFrom(event)`. On the interactive path
  the inbound event is stored nowhere, so it is handed an `Event` built for the call: the caller's
  tracing as its tags, and a reference with a freshly minted id under a position that names no stored
  event, fit to key a translation and for nothing else. `TranslateTest` pins it
- Registered with the bounded context from a feature slice (`builder.inbound().translator(...)`), which is what makes that slice a `TRANSLATION`
- Two ways to run a translation, both reusing the same registered `Translator` implementations:
  - `boundedContext.inbound().incoming(inboundEvent)`: eventually-consistent. Appends the inbound event to the inbound stream; matching translators run asynchronously via projectors. Supports idempotency keys.
  - `boundedContext.inbound().translate(inboundEvent)`: interactive. Runs every matching translator synchronously in the calling thread, does **not** persist the inbound event, and returns the `List<EventReference>` of domain events raised. Throws `NoTranslatorRegisteredException` if no registered translator matches the event. Useful for integration scenarios that need to act immediately on the produced domain events.

**Dispatchers:**
- Implement `Dispatcher<OUTBOUND_EVENT_TYPE>`: `eventFilter()` over the outbound stream and `when(Event<O>)`.
  It is an `EventHandler`, not the eventstore's `Projection`: the processor builds the projection around
  it, so a dispatcher has no `initQuery()` to declare and no query to read backwards
- Implement outbox pattern for publishing events
- Registered with the bounded context via `builder.outbound().dispatcher(...)`, and subject to the naming rule below.
  This is the registry where getting a name wrong costs the most, since the bookmark records what has
  already been published to an external system
- `DispatcherDeliveryTest` pins the delivery path end to end — a fact a command records, published by a
  registered publisher and reaching a registered dispatcher's `when()` exactly once, through real
  processors. It is the only test that does: the published `PublisherTest` and `DispatcherTest` bases
  deliberately drive their component without registering it, so without this test the wiring from
  `builder.outbound().publisher(...)` and `.dispatcher(...)` could break with every suite still green

**Publishers:**
- Implement `Publisher<DOMAIN_EVENT_TYPE, OUTBOUND_EVENT_TYPE>`: `eventFilter()` over the domain stream,
  `reads()` declaring the live read models it reads, and `publish(Event<D>, PublisherContext<D,O>)`,
  which publishes zero or more outbound events. The only writer of the outbound stream
- **It decides nothing, writes no domain events and calls out to nothing.** Its context offers reads
  and `publish` and nothing else: whatever needs deciding is a command's decision recorded as a domain
  event first, and sending is a dispatcher's job. That is what makes a publisher's output a pure
  function of history, and so safe to redeliver
- **Every read is bounded, and the publisher says where** — the choice between the state as it was
  when the fact was recorded and the state as it is now is one every consumer lives with, so there is
  no read that leaves it unsaid (the same reasoning as `.live()`/`.eventuallyConsistent()`):
  `readAsOfEvent` (up to and including the event being published — the usual choice: a burst of changes
  publishes the sequence of states it went through), `readAsOf(ref)` (up to an event it names, the one
  that recorded the decision when that is not the one being published) and `readLatest` (up to the
  domain stream's head, pinned once per publication so several reads see one moment). The bound is
  `ReadModelModule.liveModelUntil` — `Projector.runUntil` on the live path. A bounded read is never
  seeded (`seed()` loads the state and answers its position in one call, and a base past the boundary
  cannot be unprojected), uses a snapshot only when its reference is at or before the boundary, and
  saves none, since it does not hold the latest state. So a read model a publisher reads as of an event
  is best kept to a decision model's size; `LiveModelProjected.seededAt` shows the fallback
- **The first publication stands.** `Publication` (impl, `module.outbound`) appends everything one
  domain event was mapped into together, keyed `<event id>/<n>` in `publish` order and tagged
  `x-published-from:<event id>` (`Publisher.TAG_PUBLISHED_FROM`) plus the source event's correlation
  id. A redelivered event (a crash between append and bookmark, a failover overlap) mapped the same way
  again is a retry the store swallows; mapped another way — possible only through `readLatest` — it mixes
  stored keys with new ones, which the store refuses with `IdempotencyKeyConflictException`. Every key
  derives from the one event, so that refusal can only mean it was published before: it is answered
  `Outcome.AlreadyPublished` and nothing is stored. Everywhere else that exception retires a processor;
  here it is the expected answer, caught before the projector sees it
- **Part of the automation aspect of the slice whose domain event it publishes** — a state change or an
  automation, which in the model simply has the integration event linked to it: there is no publisher
  element in the model, only the class in the code. Where several slices publish the same integration
  event, one publisher in a slice of its own holding the mapping (and the dispatcher) is usually better
  than one per slice; such a slice derives `AUTOMATION` (see `SliceType`). Registered from
  `configureAutomation` with `builder.outbound().publisher(...)`, it runs on the instances deploying automations, leader-only, one lease per
  publisher named by its `ProcessorIdentification` (type `publisher`), bookmarked on the domain stream.
  `build()` rejects one a slice registered from another aspect's hook, naming the slice and the hook
  (`rejectPublishersOutsideTheAutomationAspect`); one registered straight on the builder runs wherever
  the builder puts it, as every other component registered that way does
- **Its reads are declared, and checked at `build()`.** `rejectPublishersWhoseReadModelsAreNotLiveHere`
  names every declared read model not registered `.live()` on this instance — above all one registered
  only from `configureQuery`, which does not exist on an instance running automations alone — and a
  read of an undeclared class is an `IllegalArgumentException` at the read. A slice therefore registers
  the read model beside the publisher, and may also register it from `configureQuery` for its endpoint:
  **two identical live registrations of one class are one** (`ReadModelModule` collapses them), and two
  that disagree on snapshots are refused
- Operated like the other projector-driven processors: `ProcessorKind.PUBLISHER` in
  `ProcessorAdminCapability` and the management instructions, `PublisherStarted`/`PublisherFailed`/
  `PublisherStopped`, `MemberKind.PUBLISHER`, and `Observation.Publication` completing with
  `Published` or `AlreadyPublished`, its live reads nested beneath it
- `PublisherModuleTest` pins the append (the causation tag, the flow, the tags given), stop and restart,
  and every build rejection; `PublisherTestRunsOnEveryBackendTest` pins the three read modes, a second
  round publishing only what is new, the swallowed retry and the first publication standing, per
  backend; `ForeignEventTypeRegistrationTest` the foreign-type rejection

**Policies — the other form of an automation: whenever an event happens, issue a command:**
- Implement `Policy<DOMAIN_EVENT_TYPE>` (package `automation`): `eventFilter()` over the domain stream —
  one triggering event type, or several variants of one fact leading to the same reaction — and
  `Optional<Command<D>> react(Event<D>)`, answering the command to issue or nothing for an event it does
  not act on. `policyName()` (the class' simple name by default) keys its bookmark, its lease and its
  idempotency keys, and is overridden to survive a class rename. The event storming name, deliberately:
  a lilac "whenever X, then Y". Not to be confused with a business rule's "level is policy" or `RetryPolicy`
- **The gap it fills.** An automation works a to-do list, and a large share of real to-do lists hold
  exactly one item per occurrence of one event type until the command's outcome event takes it off —
  an artificial read model whose only job is to turn "an event happened" into "an item is outstanding".
  A policy reacts to the event itself. The to-do list stays the answer wherever the work needs what a
  policy deliberately has not: a deadline or the passing of time, items gathered from several facts,
  several changes conflated into one action, a port to call, or an item put aside and retried later
  while the work behind it goes on
- **It maps, and nothing more.** No context is handed to `react`, so a policy has no ports, reads no read
  models and appends nothing itself; it decides nothing either — the command decides, on its own decision
  models, inside its own consistency boundary, exactly as for a user. The alternative — a policy handed an
  `AutomationContext` and executing the command itself — loses because everything that makes the policy
  safe to redeliver (the key, the trace, the tracing, the rejection handling) would then be the policy
  author's to get right, which is exactly the hand-rolled shape `Execution.retrying()` and `Publication`
  exist to remove; and because a policy that can call a port becomes a side-effect automation with no
  way to put an item aside, which is what a to-do list is for
- **How it runs.** A `ProjectorProcessor` per policy over the domain stream, leader-only, one lease per
  policy named by its `ProcessorIdentification` (type `policy`), bookmarked like a publisher, and
  **one event at a time** (`ProjectorProcessor.inBatchesOf(1)`): a batch is the unit a failure rolls back,
  so in a larger batch every retry of a failing event would re-execute the commands of the events before
  it — harmless under the keys, but one reported command execution each, per retry round. `PolicyModule`
  runs them; the bounded context is handed in after construction (`setCapabilitiesDelegate`), as for
  automations and translators, since the module executes commands. Part of a slice's automation aspect:
  registered from `configureAutomation`, `build()` rejects one registered from another aspect
  (`rejectPoliciesOutsideTheAutomationAspect`), and its event type is checked like every other registration
- **Registration makes two choices, both mandatory, neither defaulted** — `build()` names a policy that left
  either unsaid (`rejectPoliciesWithoutTheirChoices`), the reasoning of `.live()`/`.eventuallyConsistent()`:
  ```java
  builder.policy(new CancelSubscriptionsOfCancelledSessionPolicy())
         .fromNowOn()            // or .fromTheBeginning()
         .stallOnRejection();    // or .skipRejections()
  ```
  - **Where it starts.** A policy has no to-do list remembering what is done, so deployed over an existing
    history it would issue its command for every matching event ever recorded. `fromNowOn()` makes a leader
    finding no bookmark of its own record the head of the stream as *read* before its first run — a read
    position and no handled event (`ProjectorProcessor.startingAtHeadWhenUnbookmarked`, checked on every
    promotion, a no-op once a bookmark exists); `fromTheBeginning()` replays. The handled reference is only
    ever an event the policy really handled, because that is what an operator reads it as. While nothing has
    been handled, such a processor **resumes after its read position** — the eventstore projector's
    `resumeAfterReadPosition()` — where a bookmark with nothing handled otherwise resumes from the
    beginning: right everywhere else, and here a replay of the very history the policy was deployed to
    skip. The alternative — the head placed as the handled reference — loses because the bookmark then names an
    event the policy never processed as the last one it did
  - **What a business rejection does.** `stallOnRejection()`: the `BusinessException` (a rule judged as
    violated included) escapes the reaction, so the processor retries the event with backoff while everything
    behind it waits, reported `PolicyFailed` naming the stalled event each round. `skipRejections()`: the
    rejection is the command's answer — `PolicyEventSkipped` (reason `REJECTED`) beside the command's own
    `CommandRejected`, and the policy moves on. Every other failure always stalls, and a permanent one retires
    the processor, as for any projector-driven processor. The alternative — an `onFailure` like an
    automation's with a retry-later action — loses because a policy has nothing to put an event aside in: once
    the bookmark passes an event, nothing remembers it
- **A stall has a way out: `ProcessorAdminCapability.skipStalledEvent(POLICY, name, eventId)`** and its
  remote twin `ManagementInstruction.SkipStalledEvent`. Only the event the policy is stalled on can be
  skipped (`PolicyModule` remembers it per policy), the skip takes effect at once rather than after the
  backoff (`ProjectorProcessor.retryNow()` cuts the backoff short), and it is reported `PolicyEventSkipped`
  with reason `OPERATOR`. Any other kind is an `IllegalArgumentException`: a projector retries a batch, it
  has no single event to move past
- **A redelivered event is not reacted to again, whatever the command would decide now.** `Reaction` — the
  one code path, shared with the published `PolicyTest` — executes the command under the policy as actor,
  channel `policy`, the triggering event's correlation id, and `Tracing.causedBy(event id)`, so everything
  it raises carries `x-caused-by:<event id>` (`Tracing.TAG_CAUSED_BY`) — a causation field on `Tracing` that
  no factory mints and no step carries along unless it sets it. Before reacting it looks that trace up: one
  event tagged with the policy as actor and the event as cause (`Reaction.raisedInReactionTo`, a two-tag
  lookup limited to one) means the event was reacted to, answered `AlreadyReacted` without executing
  anything. The command is also executed under the key `policy:<policy name>@<event id>`, which covers what
  the lookup cannot — two leaders reacting at once during a failover overlap — with an
  `IdempotencyKeyConflictException` answered `AlreadyReacted` as `Publication` answers it. The alternative —
  the key alone, as a publisher has it — loses on a command that raises a different *number* of events the
  second time: `CommandResultImpl.applyIdempotencyKey` keeps a single event's key bare and suffixes several
  (`<key>/1`, `<key>/2`), so one event the first time and two the second share no key, and the second
  reaction would be appended in full. A reaction whose command raised nothing leaves no trace and is decided
  again after a crash, which is why a command a policy issues is idempotent by its own rules too
- **Slice type.** A policy is `MemberKind.POLICY`, counted by `SliceType.of` as a command, the event it
  raises and a *triggering* event; `SliceType.derive` takes the triggering events as a sixth count
  (the five-count form delegating with none), and a command beside a triggering event is an automation the
  way a command beside an inbound event is a translation — where a command beside a raised event is a state
  change. The modeler holds the triggering events as a slice element of their own for the same reason
- Operated like the other projector-driven processors: `ProcessorKind.POLICY`, `PolicyStarted` (carrying
  both registration choices — nothing else states them), `PolicyProcessed`, `PolicyFailed`, `PolicyStopped`,
  `PolicyEventSkipped`, and `Observation.PolicyReaction` completing with `Reacted`, `Ignored`,
  `AlreadyReacted`, `ReactionRejected` or `ReactionSkipped`, the command execution nested beneath it
- `PolicyModuleTest` pins the reaction end to end (the cause, the flow, the actor), both starting points (the
  head recorded as read and nothing as handled, the handled reference only ever an event really handled, a
  restart before anything was handled not replaying the history), both
  rejection handlings, the operator's skip, the admin surface and every build rejection;
  `PolicyTestRunsOnEveryBackendTest` pins the trace lookup and the keys per backend, including a command that
  decides otherwise on a redelivery; `SliceTypeTest` the derivation

### Registration is wildcard-typed, and `build()` is where the event types are checked

**Every registration on `BoundedContextBuilder` takes a wildcard** — `readmodel(Class<? extends
ReadModel<?>>)`, `readmodel(ReadModel<?>)`, `aggregate(Class<? extends Aggregate<?>>)`,
`automation(Automation<?,?>)`, `policy(Policy<?>)`, and on `inbound()`/`outbound()`
`translator(Translator<?,?>)`, `publisher(Publisher<?,?>)`, `dispatcher(Dispatcher<?>)` and their
`readmodel(...)` — so the
compiler admits a payments read model on the banking context. The builder knows the three event types
(`newBuilder` resolves them off the context interface and calls `eventTypes(...)`), but only at
runtime: it is typed `BoundedContextBuilder<C>`, and Java offers no way to project `D`, `I` and `O`
back out of `C extends BoundedContext<D,I,O>`.

- **The failure it prevents is silent, which is why it is checked at all.** The framework hands a
  component its events through an erased `Projection`, so nothing casts and nothing throws; the
  component's own query or filter names stored types that never occur on this context's stream, so the
  query matches nothing and the read model, dispatcher or todo list simply stays empty, for good —
  no exception, no `BoundedContextEvent`, no log line. Same shape as an automation whose todo list
  nobody projects, and caught in the same place for the same reason
- **`rejectComponentsOfAnotherContextsEventTypes` runs first among `build()`'s rejections**, naming
  every offender at once with the component, the event type it was declared over and this context's —
  both fully qualified, since the mistake this catches is two contexts whose event roots often differ
  by package alone. It runs first because a component of the wrong context usually trips the later
  checks too, on facts that are beside the point
- **Only *unrelated* types are refused.** A component over a **supertype** of this context's root is
  legitimate — the dashboard's analytics `ReadModel<Object>` projects whatever it is handed — and so is
  one over a **branch** of the sealed hierarchy, whose query or filter is what keeps the other branches
  away from it. Neither can be told from a mistake from here, and a check that rejects a legitimate
  registration is worse than none (the rule `rejectAutomationsWhoseTodoListIsNotProjectedHere` already
  states). A declaration that fixes no event class at all — a generic read model registered as an
  instance, whose class implements `ReadModel<E>` — is not evidence of the wrong one either, and passes
- **The alternative — `BoundedContextBuilder<C,D,I,O>`, which would put this in the compiler — loses
  on what it costs every slice.** Java can infer the quartet at `newBuilder(Class<C>)`, but not at a
  *use* of the builder type, so `Slice<C>`'s four `configure...` methods, `FeaturesSpecification`,
  `AggregateSpecification`, both read model specifications and `AdapterBinding` would all carry it, and
  every slice a user writes would declare `void configureQuery ( BoundedContextBuilder<Banking,
  BankingDomainEvent, BankingInboundEvent, BankingOutboundEvent> builder )` where it now names one
  type. That is the same trade the `BankingApi` alias exists to avoid, paid at every slice, for a check
  the builder can make itself from what it already resolved
- **All four of `build()`'s rejections run after the feature slices have been configured**, which is
  the only point at which they see everything they are about: a slice registers from
  `configureCommand`/`configureQuery`/`configureAutomation`/`configureProjection`, and those run
  *inside* `build()`. Placed before the scan — where they used to be — they saw only what was
  registered directly on the builder, so a read model without a mode, a live model nothing can
  construct, an automation whose todo list is not projected here and a component of another context
  all went unchecked for the way components are normally registered at all. They still run before any
  module is constructed, so a declaration error costs no processor, no subscription and no projector's
  bookmark round trip
- **They stay one phase on the builder rather than moving into the modules**, which is where each kind
  is otherwise handled. A module is constructed after the streams are open and would fail on its own
  kind only, so a deployment with a foreign translator and three foreign read models would learn about
  them one build at a time, and a pure declaration error would open a store and four streams before
  saying so. `ProcessorNames` is the same call made for the same reason: one validator the four
  registries share, not one rule per module
- `TypeArguments` resolves the argument through the generic superclass or superinterface it is bound
  on, so a read model extending `PublishingReadModel<BankingEvent,...>` answers the same as one
  implementing `ReadModel<BankingEvent>` directly. `ForeignEventTypeRegistrationTest` pins the six
  registrations, both of an automation's and a translator's two event types, every offender being named
  at once, and the three shapes that are deliberately accepted;
  `FeatureSliceScanIsPerContextTest.aComponentASliceRegistersIsCheckedToo` pins that a slice's
  registrations are checked too, and fails with nothing thrown if the checks move back before the scan

### A component declares a query only where it can use one

**A component the framework reads forward from a bookmark declares an `EventFilter`; one read per
call declares an `EventQuery`.** The eventstore keeps the two apart — the filter says which events are
relevant, the query how they are read (direction, limit, `notAfter`) — and a component offering a
query where only a filter can be followed is one whose mistakes compile and then misbehave silently.

- **`Translator`, `Publisher`, `Policy` and `Dispatcher` declare `eventFilter()`.** Each is driven by a
  `ProjectorProcessor` from its bookmark, forward, every run; the module wraps the filter in
  `EventQuery.of(...)` for the projector. `Dispatcher` extends `EventHandler` rather than `Projection`
  for the same reason, so it cannot declare an `initQuery()` the eventstore would ignore under a bookmark.
  The interactive `translate(...)` path matches translators on their filter, as the async one does
- **`Aggregate.eventFilter(Tags identity)` decides both what an aggregate reads and what its append
  checks** (`ProjectionTowardsAggregate`, `AggregateEventAppenderImpl`). Left at its default —
  `EventFilter.forTags(identity)` — it is the classical aggregate: everything about it is its history,
  and anything new about it conflicts. Narrowed, the events it leaves out are neither read nor checked,
  which is the DCB rule every decision model follows. The alternative — the check always on every event
  with the identity's tags while the read follows the override — loses because the check's reference is
  the last event *read*, so an event the aggregate does not read, stored after that one, conflicts every
  append and every retry: the aggregate can never append again. `AggregateFilterTest` pins the default,
  that case, and both kinds of event arriving between load and append
- **`ReadModel`, `TodoListReadModel` and `DecisionModel` declare `eventFilter()` and keep an overridable
  `EventQuery`** — the eventstore's `Projection`: `eventQuery()` defaults to `EventQuery.of(eventFilter())`,
  and is overridden only where the live path uses more of it: a live model or a decision model reading the
  newest event backwards with a limit of one builds `EventQuery.of(eventFilter()).backwards().limit(1)`,
  and `initQuery()` is the savepoint pattern. The alternative — a filter-only interface for background
  read models — loses because it splits one concept in two for a read model registered both ways, and
  moves the choice of projection from the registration into the type
- **So an eventually consistent registration is held to a forward read at `build()`**:
  `rejectEventuallyConsistentReadModelsThatCannotBeReadForward` names every eventually consistent read
  model — a todo list included — whose `eventQuery()` reads backwards, is limited or carries a
  `notAfter`, or which declares an `initQuery()`. On a bookmarked projector a backwards query walks into
  older events, a limit or a `notAfter` stops the read model for good, and the eventstore ignores an
  `initQuery()`. A filter's own item bounds are business bounds and a forward read follows them, so
  they pass. `EventuallyConsistentReadModelReadsForwardTest` pins each refusal, all of them named
  together, the bounded filter accepted, and the same read model accepted live

### A feature slice is scanned for the bounded context it declares

**A slice says which context it belongs to — `class OpenAccountFeatureSlice implements Slice<Banking>`
— and package scanning hands back a bare `Class`, so the cast to `Slice<C>` is unchecked.** Nothing
held a slice to the context it named: two bounded contexts whose slices share a root package each
discovered *all* of them, ran the other's `configure...` methods against their own builder, and counted
the other's slices in their own inventory. The banking examples are that layout — `Banking` and
`ClosingTheBooks` both scan `...examples.banking` — so this is the ordinary case, not a corner.

- **A slice that is not this context's is dropped, not rejected.** One package holding several
  contexts' slices is a legitimate layout, so "not mine" is a filter and not a mistake. It is kept out
  of *both* inventories: a slice of another context is not an undeployed slice of this one — which is
  what `disabledFeatures` means — it is none of this context's business
- **The test is assignability, in the direction the slice is used.** A slice is handed this context
  through `startCommand(C)` and a `BoundedContextBuilder<C>` through `configureCommand`, so it
  qualifies exactly when the type it declared can accept the one being built: a slice over a
  *supertype* (`Slice<BoundedContext<?,?,?>>`, deployed by every context) serves it, one over a sibling
  or a subtype cannot. A raw `Slice` fixes no context and is kept, on the same rule as a component
  whose declaration fixes no event type
- **The filter runs on the class, before the slice is instantiated.** A scanned package may hold
  classes that are none of this caller's business, and `instantiateAndConfigure` turns a throw from a
  constructor into the caller's build failure — so another context's slice must not be constructed
  here at all. That is what the `Predicate<Class<?>>` overload of
  `AnnotationBasedDiscoveryAndConfiguration.instantiateAndConfigure` is for, and it is the one thing
  that separates it from the instance predicate a `filter(...)` supplies: that one says "not here",
  this one says "not mine"
- **What a mistyped slice now costs is silence** — it is simply not deployed, where before it was
  deployed by the wrong context. The skip is logged at DEBUG rather than INFO, since a package
  deliberately shared between contexts would otherwise log every other context's slices on every build;
  a slice that does not turn up is diagnosed by turning that logger up. The registration check above is
  the backstop for the other half of the mistake — a slice that declares the right context and
  registers another one's components, which no filter on the declaration can see
- `FeatureSliceScanIsPerContextTest` pins it over a package holding two contexts' slices plus one
  declared over a supertype: each context deploys its own and the shared one, the foreign slice is
  neither configured nor counted in either inventory, and the same package scanned by the other context
  yields the mirror image

### A slice's annotation carries what the code cannot say

**`@FeatureSlice` holds a `chapter`, and nothing that can be read off the class.** The name
is the class' simple name minus `FeatureSlice`, the bounded context is the `C` of `Slice<C>`, and the
type is derived from the components the slice registers. A value repeated in the annotation would be
one nobody checks, agreeing with the code only by luck; the reported descriptor
(`BoundedContextEvent.FeatureSlice`) is filled from the code instead, in `SliceRegistry.describe`.

- **The context on the descriptor is the simple name of `C`** (`SliceRegistry.contextOf`, through the
  same `TypeArguments` the scan uses), so it names the type the slice *declares*: for a slice declared
  over a supertype that is the supertype, for a raw `Slice` it is `null`. The context *deploying* the
  slice is the one the surrounding event is about, so the descriptor does not repeat it.
- **The type is `SliceType.of(members)`** — the Sliceworkz Modeler's `SliceTypeDerivation`, ported as
  `SliceType.derive(commands, readModels, producedDomainEvents, triggeringDomainEvents, inbound, outbound)`, over the slice's
  registered `SliceMember`s mapped onto the model's elements: a command or an aggregate is a command
  raising events; a read model is a read model; an automation is a command issued from a read model (its
  todo list, counted whether or not the same slice registers it); a policy is a command issued for a
  triggering domain event, the other form of an automation; a translator is an inbound event and
  its command; a publisher and a dispatcher are an outbound event — in the model a publisher is no element
  of its own, only the integration event linked to the slice whose domain event it publishes — so a publisher
  counts as that domain event and an outbound event, and a state change or an automation that also
  publishes keeps its type. A slice that *only* publishes (no command, no inbound event: the domain events
  it publishes for and the outbound event, reading read models or not) is an automation: the separate
  publishing slice several slices share when they publish the same integration event. The code cannot say which events a command raises, so
  every command is taken to raise one. Porting the rule rather than writing one for code is the point:
  a slice in the code and the same slice in the model come out as the same type, which is what makes
  comparing the two meaningful. The modeler's `SliceTypeDerivation` delegates to `SliceType.derive`, so the
  rule lives here, once.
- **A read model member says how it is projected**: `SliceMember.projection` is `LIVE` for a read model
  registered by class and `EVENTUALLY_CONSISTENT` for one registered as an instance — the overload decides
  it, and `build()` holds the registration to it, so it is recorded with the member rather than at
  `.live()`/`.eventuallyConsistent()`. The aspect cannot say it: a live lookup only a command reads sits in
  the command aspect, and without the projection a reader such as the dashboard took it for a projector that
  never started until it was first read. `null` for a member that is no read model and on events written
  before the field existed; the three-argument constructor leaves it `null`, so existing callers compile.
- **A member that declares a filter says which event types it reads**: `SliceMember.reads` holds the stored
  names (`EventType.of`, so `@EventName` is honoured and a sealed interface stands for every type under it)
  read off a translator's, publisher's, dispatcher's or policy's `eventFilter()` and the `eventQuery()`
  filter of a read model registered as an instance, at registration (`BoundedContextBuilderImpl.eventTypesRead`).
  It is what lets a reader wire a context together before anything has run — which dispatcher sends which
  outbound event, which translator takes which inbound one. Empty for a filter matching nothing; `null`
  where the types are not known: an item naming no type (match-all, tags only), a filter that throws when
  asked at registration (the processor is what has to deal with that, and does), a live read model (only
  its class is known), a command, an aggregate, an automation (it reads its to-do list), and every event
  written before the field. The alternative — an untyped filter reported as an empty set — loses because
  "fed nothing" and "fed everything" would read the same. What a publisher *writes* is deliberately not
  reported: it is not declared anywhere, and a reader learns it from the outbound stream, where every
  event carries its publisher as `x-actor`. `SliceMemberReadsTest` pins it, through a monitoring stream too.
- **Two consequences of reading the type off the registrations**, both documented on `SliceType`:
  - Only what is registered counts. A slice that only wires an endpoint in `startCommand` is
    `UNDEFINED`; `builder.command(...)`, which is purely declarative, makes it a state change. A
    scheduler executing a command is a state change by its parts. And a command beside a read model is
    an automation, exactly as the model reads it — a slice that is a state change and a state view at
    once is two slices in Event Modeling.
  - Only what is deployed is registered. A slice is configured for the aspects its instance runs, so the
    type on the descriptor is the type of what *this instance* deployed of it (an undeployed slice is
    `UNDEFINED`), and a reader combining instances — the dashboard — derives it again from the union of
    their members.
- **The alternative — keeping `type` on the annotation, checked against the registrations at build
  time — loses** because a check can only ever reject what the derivation would simply compute, and it
  fails the build over a label: every slice would state its type once in the annotation and once in its
  `configure...` methods, with the build policing that the two agree.
- **There are no free-form tags on a slice.** Which slices a deployment runs is the builder's
  `features().filter(...)` — over the slice's name, chapter, class or package — and which parts of them
  its aspects. The alternative — labels on the annotation for a filter to select on — loses because
  nothing checks them against anything, so they drift into as many spellings as there are authors, and
  the split they served is the one aspects already make. A `tags` property on a stored descriptor is
  ignored when it is read back, as any property this version does not know.
- `SliceTypeTest` in the api module pins the rule and the mapping; `BoundedContextListenerTest.
  commandExecutedIsAttributedToOwningSlice` a derived type and context on a real descriptor.

### Business capabilities — what a slice offers outside the application's own screens

[BUSINESS-CAPABILITIES.md](BUSINESS-CAPABILITIES.md) is the user-facing guide; keep it in step via links. A slice declares
`builder.capability().forPersons(API).forAgents(API, MCP)` (package `org.sliceworkz.eventmodeling.capabilities`);
`BusinessCapabilities` (impl) collects the declarations and `build()` checks them.
- **It records and checks, and opens nothing.** Endpoints, keys and MCP servers belong to what is built on it: the
  framework has no network. `businessCapabilities()`, `businessCapabilityOf(Class)` are on `FeatureSliceCapabilities`, the
  owner's, beside the slice inventory
- **`BusinessCapability`, not `Capability`**: the framework's own `*Capability` types are what the holder of a context may
  call
- **A component is resolved by its exact package**, as `SliceRegistry` attributes a command, so a sub-package or a helper
  elsewhere belongs to none and stays closed. Therefore a slice sharing its package with another of the context, deployed
  or not, may declare nothing: `SliceRegistry`'s first-one-wins is harmless for a report and an open door here
- **The id is `<context interface>/<slice>` in kebab case and wire format** (keys name it); `.id(...)` keeps a renamed
  slice's. The context's part is the interface being built, not the `C` the slice declares, so a slice over a supertype has
  the id of the context deploying it
- Announced once, on `BoundedContextStarting.businessCapabilities` (`null` on an event from before), rather than on the
  `FeatureSlice` descriptor, which rides on every work event
- **`Tracing.keyId` (`x-key-id`) is a call made with a key and `caller` (`x-caller`) who made it**; `RuleBook` blocks every
  override of one with nobody to ask (`Tracing.nobodyToAsk()`, `NOT_WITH_A_KEY`: all but `Caller.PERSONS_AGENT`), after the
  command's own refusal, whose reason is more specific. The key's name is deliberately not on it: it is free
  text a person typed, on a tag no erasure reaches. `inFlowOf` does not carry it: a later step is not made with the key
- `BusinessCapabilityTest`, `BusinessRuleEnforcementTest.aCallMadeWithAKeyOverridesNoRule` (with its neighbours) and
  `TracingTest` pin it

### Component names are bookmark keys

**A read model, an automation, a translator and a dispatcher are each identified by a name**, which
becomes the `id` in `ProcessorIdentification` and therefore the reader name of the bookmark recording how
far that component has been projected. The name is the class' simple name, except for a read model, which
may override `readmodelName()` — which is how one read model class serves several instances under
different names. Two properties are load-bearing, nothing further down checks either, and both are now
enforced at build time by `ProcessorNames`, the one validator all four registries run their components
through:

- **Unique within its kind.** Two components sharing a name share one bookmark, so each advances it past
  events the other never saw. Nothing throws and nothing is logged: the events are simply never handled,
  and for a dispatcher that means never published. This is why it cannot be left to a naming convention
- **Stable across restarts.** A name a class cannot supply the same way twice gives a fresh bookmark on
  every start, so the whole stream is handled again from the beginning at every boot. An anonymous class
  has no simple name at all; a generated one (a lambda, a proxy, a bytecode-generated subclass) has a name
  like `Foo$$Lambda/0x00007f...` regenerated per JVM run. For a dispatcher that is duplicate publishing to
  an external system on every restart — the worst outcome the framework has

The shape of the class is only held against a component **when the name it supplied is its class' simple
name**, i.e. when it did not name itself. An anonymous read model returning a stable `readmodelName()` is
perfectly able to key a bookmark and is accepted; an anonymous one falling back to the default is not.

Two of these used to be missing entirely. Dispatchers had no duplicate check at all, and neither
dispatchers nor translators had the shape check — an anonymous one failed deeper down with a bare
`id is required` naming neither the component nor the reason. `DuplicateDispatcherNameTest`,
`DuplicateTranslatorNameTest`, `DuplicateAutomationNameTest` and `DuplicateReadModelNameTest` pin the
four registries down; they are plain `@Test`s, since this is framework behaviour rather than storage
behaviour.

### Registering by class names the class that could not be constructed

`translator(Class)` and `dispatcher(Class)` construct the component themselves, so every way that can
fail is a property of the class registered: no no-argument constructor (the ordinary shape of a
component that has to be registered as an *instance*), one the framework cannot reach, an abstract
class or an interface registered where an implementation was meant, and a constructor that ran and
threw. All four are `IllegalArgumentException` now, like every other registration rejection on this
builder, naming the class, the kind it was registered as and the remedy — and a throwing constructor's
own exception is the cause, not the `InvocationTargetException` reflection wrapped it in. The
alternative — a bare `RuntimeException` around each reflective exception type — loses because such a
failure carries no message at all: a stack trace naming neither the component nor the reason, with
what the constructor threw buried a cause deeper still than the reflective wrapper. The wording follows the
eventstore's upcaster instantiation, which is the same mistake one layer down.
`RegisteringByClassTest` pins the four, as a plain `@Test`.

### Correlation ids — one flow, one id, reused at every step

**Every event the framework appends carries an `x-correlation-id` tag naming the flow it belongs to**,
alongside the other `x-*` tracing tags `Tracing.storeOn` writes. A flow is command → domain event →
todo list → automation → raised/outbound event, across bounded contexts; the id is reused, never
re-minted, across those steps, which is what makes "show me everything of this flow" a tag query:
`EventQuery.of(EventFilter.forTags(Tracing.TAG_CORRELATION_ID, id))`. Tag matching
is containment, so the extra tag changes no existing query and no DCB boundary.

- **The actor is an opaque id, never a personal identifier.** Every `x-*` tag is stored in the clear and survives
  every erasure of personal data, so the actor an edge binds is the application's anonymous id of the user (a random
  UUID it minted for the account; `SecurityUser.userId()` in the Sliceworkz plugins) or a component's name, never the
  name a person signs in with, an e-mail address or an identity provider's id. The framework stores whatever it is
  given; `Tracing`'s javadoc says so where the value is chosen
- **Minting happens in the `Tracing` factories only** (`init`, `actorAndChannel`, `automation`,
  `kernel`) — never in the canonical constructor, `readFrom` or `storeOn`. That is load-bearing: a
  tracing copied field by field or read back from a stored event reproduces the id exactly instead of
  silently starting a new flow, and all events of one append share one id. An edge that wants its own
  id sets it with `.correlationId(id)` and binds it; an `execute`/`incoming` with no tracing bound gets
  one minted by the substituted `Tracing.init(instance)`, so every flow has an id from its first event
- **Translators continue the flow of what they translate.** The async path derives a per-event tracing
  in `InboundModule.TranslatorAdapter`: the inbound event's correlation id when it carries one, a fresh
  id when it does not (one inbound event is one flow). The interactive `translate(...)` path carries
  the caller's tracing through. Both wrap the translator's context in `TracingTranslatorContext`, which
  binds the tracing around every capability call it forwards (`BoundTracing`) — without it, a
  translator's raised events carried only instance tags, losing actor and channel too
- **Automations are the one hop the framework cannot bridge alone**: a todo item is a user type
  projected out of history, and nothing links it to the event that put it on the list.
  `CorrelatedTodoItem` is the opt-in link — the todo list captures
  `Tracing.readFrom(event).correlationId()` in its `when(...)` and carries it on the item;
  `handle`/`onFailure` are then handed a context whose tracing carries that id (per item — one batch
  spans many flows). The derivation lives in `AutomationBatch.correlatedContexts`, with the rest of
  the batch semantics, so the published `AutomationTest` harness exercises exactly the rule production
  runs. Items that do not implement it keep the batch-level tracing, whose id names the automation
  run. `OrdersReadyToDispatch`/`DispatchOrderAutomation` in the benchmark module is the worked example
- **A component's tracing is bound for as long as its own code runs, not only around the calls its context
  forwards.** `AutomationBatch` binds the item's tracing (`TracingScope`) around `handle` and `onFailure`,
  and around what it logs of a failing item, so the line carries the item's correlation id,
  `InboundModule` binds the translation's around `translate`, and `OutboundModule` binds a dispatcher's — the
  dispatcher as actor, channel `dispatch` (`OutboundModule.CHANNEL`), the dispatched event's correlation id —
  around `when`. That is what keeps a call the component makes *itself* in its flow: a port whose adapter
  executes a command on another bounded context (a notifier, a lookup that records something) runs that
  command under the component's actor, channel and correlation id, where with nothing bound the other context
  minted a `Tracing.init` of its own, reported the command as the kernel's and broke the flow. The context's
  forwarded calls still bind their tracing per call, which is the same tracing. A policy needs nothing: it
  reaches nothing but the command `Reaction` executes under its tracing. `CorrelationPropagationTest`'s three
  `aCommand…CausesThroughAPort…` scenarios pin it, each with a "port" executing on the context from inside
  the component's own code
- **Policies continue the flow by themselves, and name the cause.** A policy reacts to the event itself,
  so `Reaction` carries that event's correlation id onto the command it issues with nothing to opt into,
  and tags what the command raises `x-caused-by:<event id>` — the causation link, the policy counterpart of
  the publisher's `x-published-from` (see Policies above)
- **Monitoring events are correlated with what they report on**: `BoundedContextEventEmitter` carries
  the triggering operation's correlation id onto the `BoundedContextEvent`s it emits (both branches —
  also when the tracing has no actor and the kernel actor is substituted), so a `CommandExecuted` on
  the monitoring stream is findable under the same id as the domain events the command raised
- **An edge makes one request one flow by binding its tracing to the thread: `TracingScope`.** An HTTP
  layer binds the request's tracing upfront (`try ( TracingScope s = TracingScope.bind(tracing) )`, or
  a before/after handler pair) and the framework picks it up wherever it has none of its own on that
  thread: the context's capabilities (`execute(command)`, `read`, `event`, `evaluate`, `aggregate`, and
  `incoming`, `translate` and `read` on `inbound()`/`outbound()`) use it instead of minting (`BoundedContextImpl.callerTracing()`), and a
  **monitored port call** with no component tracing — a REST endpoint's own call, attributed to its
  slice — is reported under it (`PortReporter.start`). The innermost binding wins, a component's own
  context binds the tracing of what it handles around every call it forwards, and nothing is
  inherited by another thread; processor threads carry the tracing of the events they handle. The
  alternative — a correlation id per call — loses because an endpoint that checks access through a
  port, reads and then executes becomes three unrelated flows in the monitoring record. A binding
  belongs to its thread: `close()` restores what was bound before (scopes nest), is idempotent, and
  does nothing on another thread
- **No capability takes a tracing as an argument; binding one is the only way to say who a call is
  for.** The alternative — a `Tracing` parameter overload beside every capability method — loses
  because it doubled every overload set (`execute` and `executeWithRetry` in eighteen forms, seven `event`
  forms) for something an edge decides once per request, and a caller passing a tracing to one call and
  none to the next split its own flow with nothing to say so. `TracingScope.call(tracing, () -> ...)` and
  `run(...)` are the expression form for one call made on someone's behalf. A `read(X.class, tracing,
  id)` left over still compiles — `Object...` takes a `Tracing` as readily as an id — so
  `BoundedContextImpl.read`/`readUnbounded` refuse a `Tracing` among the parameters with the remedy
  (`LiveModelConstructionThroughAReadTest`). Inside the framework the component
  contexts (`AutomationContextImpl`, `TranslatorContextImpl`, `TracingTranslatorContext`, `Reaction`)
  bind their tracing around each forwarded call with `BoundTracing` (impl), and `BoundedContextImpl`
  keeps its traced methods private
- `CorrelationPropagationTest` pins every hop; `TracingTest` pins minting, the tag round trip, and
  that a legacy event without the tag reads back as a null id (never a minted one); `TracingScopeTest`
  the binding, and `MonitoredPortTest.aRequestsBoundTracingIsTheFlowOfItsPortCallsAndOfTheCommandItExecutes`
  (with its two neighbours) the port call and the command picking it up, and an inner binding winning

**A flow says where it came in: `Tracing.enteredThrough()`, the tag `x-entered-through`.** An `Entry` is a channel (`UI`,
`API`, `MCP`) and the application on it, written `API/fleet-data/v1`. An edge binds `tracing.through(entry)`, which sets the
step's own `channel` to the entry's too; `inFlowOf` hands the entry on with the correlation id and leaves the channel, so an
automation's event says `x-channel:automation` and `x-entered-through:API/fleet-data/v1`; `CorrelatedTodoItem.enteredThrough()`
hands it across a todo list. The two are one tag because a name alone is ambiguous (an API and an MCP server may share it).
The key and the caller are the call's alone and go no further, but the monitoring events of that call carry all of them.
`CorrelationPropagationTest` and `TracingTest` pin it.

**A flow can be followed: `Tracing.sampled()`, the tag `x-sampled`.** Someone watching a context wants the detail of
some flows and not of all; the mark says which, and the framework only carries it: `storeOn` writes the flag tag,
`readFrom` reads it, `Tracing.inFlowOf(event)` takes it over together with the correlation id wherever a component
reacts to an event (translator, publisher, dispatcher, policy), and `CorrelatedTodoItem.sampled()` hands it across a
todo list, as `correlationId()` does. No behaviour, query or boundary depends on it, and a flow nobody follows stores
nothing more. An edge binds a tracing that is marked; `BoundedContextObserver.follows(...)` decides at the start of a
command, an evaluation or a read, for what an edge cannot know (which context, which command): whoever watches says
what it wants followed, so there is no setting of its own to pass along. A throwing observer follows nothing. The observer is asked the same before work a component starts on its own (`Following`, impl): an automation's item, a translator's inbound event, a policy's reaction, a publication and a dispatch, each with the component's class, so work nothing followed set off (a time-driven automation's item, an event from outside) is followed when the observer wants it. An automation's item that names no flow gets a correlation id of its own when followed, so it does not take its batch along; `Dispatch`, `Publication` and `PolicyReaction` carry the tracing the work runs under, as `TranslatorInvocation` and `AutomationItem` do. `TracingScope` also puts the bound correlation id in the logging context
(`MDC_CORRELATION_ID`), so a log line names its flow. `FlowSamplingTest` pins it.

**An instance heartbeat — a killed process says nothing, so liveness is a bookmark, not an event:**
- **The problem.** A reader of the monitoring stream learns a process is gone when it reports
  `BoundedContextStopping`/`Stopped` (a JVM shutdown hook terminates the context) or a later process
  takes over its instance. A SIGKILL, an OOM kill or a lost machine does neither, so an idle context on a
  dead process reads as running for as long as the stream is kept — while its leases have long moved on
- **`StreamAppendingBoundedContextListener` keeps a heartbeat per context it reports on**: from
  `BoundedContextStarting` until `BoundedContextStopping` it places a read position at the monitoring
  stream's head every interval (`InstanceHeartbeat.DEFAULT_INTERVAL`, 30s; the two-argument constructor
  sets it, `Duration.ZERO` turns it off), under `InstanceHeartbeat.reader(context, logical, physical)`
  with the instance, the process and the interval as tags. Terminating removes it, so a row left with an
  ageing `updatedAt` is a context that went away without saying so. `stop()` keeps beating — the process
  is up, listening for the instruction to start again, and its stop is reported `restartable` (see
  "Management") — so the heartbeat says the *process* lives, not what the context does
- **A bookmark, not an event**: one row per deployed copy of a context, overwritten by every placement,
  whose `updatedAt` every placement refreshes (Postgres upserts `updated_at = CURRENT_TIMESTAMP`, the
  in-memory store stamps each placement). The alternative — a heartbeat event — loses on volume: a
  million events a year per instance at 30s, kept for nothing. A read position rather than a handled
  reference, so a heartbeat at the head reads as a reader fully caught up and never as one lagging
- **One virtual thread per listener beats for every context it serves**, created on the first
  `Starting`, ended when the last context terminates, parked on a `Condition` between beats. A beat and
  the removal at termination take one lock, so a beat in flight cannot resurrect a removed row. A failing
  beat logs WARN once and DEBUG until one succeeds; a closed monitoring store ends the beats
- **`InstanceHeartbeat` is the wire format and the reader's helper**: the reader prefix, the tag keys,
  `of(Bookmark)` → `Beat`, and `MISSED_BEATS_BEFORE_UNRESPONSIVE` (3): a beat older than three intervals
  belongs to a process presumed gone. The stamp is on the storage's clock; a reader on another machine
  allows for skew (the dashboard judges against its own clock unless the newest beat is later)
- `InstanceHeartbeatTest` pins it per backend: the beat at the head with its tags, an idle context's beat
  refreshed, termination removing it with no beat in flight putting it back, `stop()` beating on, no
  heartbeat at a zero interval, and the overdue rule

**The application's version is announced, when the application says it.** `BoundedContextBuilder.applicationVersion(v)`
(stripped; null or blank refused) puts the version of the application a context runs in on
`BoundedContextStarting.applicationVersion`, so a reader of the monitoring stream such as the dashboard can tell which
build each instance runs. A payload field and not a tag: it is said once per start and read only off that event, where a
tag would be stored on every event for a question nobody queries by. The framework does not guess it — a context's
classes sit in a jar of their own, whose version need not be the application's — so a context given none announces
`null`, as does an event stored before the field existed. `ApplicationVersionAnnouncementTest` pins it

**BoundedContextListener — observability that cannot fail the work it observes:**
- Register one on the builder (`.listener(...)`) to receive every `BoundedContextEvent` the kernel
  produces. `StreamAppendingBoundedContextListener` appends them to a stream, which means the listener
  does I/O on the caller's thread and can fail exactly like any other event-store call
- **A listener failure is never the caller's failure, and never silent.** `BoundedContextEventEmitter`
  contains every delivery: the exception is caught, reported to the context's observer through
  `BoundedContextObserver.listenerFailed(context, event, failure)` and logged at ERROR, and
  the operation carries on as if no listener were registered. Unguarded, the throw was not merely noise
  at three call sites:
  - `CommandExecuted` is emitted **after** the command's domain events are durably appended, so a
    throw reported a command that had succeeded as failed — and the caller's natural response to that
    is to execute it again. Worse, it landed in `DCBModule`'s own `catch ( RuntimeException )`, which
    then emitted `CommandFailed` for that same successful command: the observability record said the
    opposite of what happened
  - In `AutomationProcessor`, `AutomationProcessed` is emitted **before** the processor bookmarks the
    events the batch produced, so a throw skipped the bookmark and the processor re-read a todo list it
    had already worked
  - A projector's run listener (`EventuallyConsistentReadModelUpdated`) throws *inside* the projection
    loop rather than beside it
- The two processor loops have a catch-all of their own, so they degraded into an error-and-retry cycle
  rather than dying — which is exactly why containment belongs at the emitter: a loop's catch-all cannot
  tell a broken listener apart from a broken projection, and answers both by abandoning the round
- **Every duration on a `BoundedContextEvent` is a `long` in microseconds, on a monotonic clock**, and
  is named for its unit: `Metrics.durationMicros` (commands, decision models, live and eventually
  consistent read models, aggregate loads, automation batches), `BoundedContextStarted.startupDurationMicros`,
  and the port events' `durationMicros`/`totalMicros`/`maxMicros`. All of them are measured through the
  impl's `Elapsed` (`System.nanoTime()`), so they compare directly: a port call nested in a command is
  never reported longer than the command, and a command finishing in 40 µs does not read as taking no
  time. The alternative — a coarser unit for the operations that are usually slower — loses because the
  same operation is fast on one deployment and slow on another, and a reader comparing two durations
  would have to know which unit each came in. Deadlines, timeouts and timestamps are not durations
  reported to anyone and stay on the wall clock. A log line renders a duration with `Elapsed.describe`
- **The value records nested in these events carry `@JsonIgnoreProperties(ignoreUnknown = true)`
  themselves** — `Metrics`, `Failure`, `FeatureSlice`, `SliceMember`, `PortBinding`, and `PortCaller`,
  `AutomationStatus`, `ProcessorStatus` from their own packages. The annotation on `BoundedContextEvent`
  reaches only the records implementing it, and a property a newer writer added to a nested record
  fails the whole event under the store's strict deserializer, which for a dashboard reading a shared
  monitoring stream is every event of that shape. `BoundedContextListenerTest` pins it
- **`Error` is deliberately not caught**, matching the eventstore's rule for its own append listeners:
  an exhausted heap is not a listener problem to absorb
- **Nothing replays what a failing listener missed.** The event is dropped and the next one is delivered
  normally, so the stream a listener writes is a best-effort record. A listener that must not lose
  events buffers and retries inside its own implementation
- **The log is throttled, the observer never is.** This sits on the hot path of every command, so a
  listener broken by a storage outage fails once per command and a stack trace each would bury the cause
  under its own symptoms. The first failure of a run logs in full; identical repeats are counted and
  summarised at most once a minute carrying the suppressed count; a different exception type reports
  immediately; recovery logs a WARN naming how many events were lost. Alert on what the observer is
  told, which keeps the exact rate
- **A listener that always throws does not stop the context coming up.** Failing the boot would turn a
  transient blip in whatever the listener writes to into an outage of the application it only observes
- `BoundedContextListenerFailureTest` pins all of this down: a command whose `CommandExecuted` delivery
  throws still appends and still returns its reference, is never reported as `CommandFailed`, the
  delivery after a failing one still arrives, every failure reaches the observer, and the projector and automation
  both keep making progress

### Ports and adapters — monitored calls

**A slice reaches outside its context through a port, and a port can be monitored.** The application binds
an adapter on the builder, `.adapter(gateway).forPort(PaymentGateway.class)`, and a slice takes it with
`builder.port(PaymentGateway.class)` while it is configured. Adding `.monitored()` — or
`.monitored(PortMonitoring...)` — before `forPort` hands the port out as a `java.lang.reflect.Proxy` that
times every call and reports how it ended; an unmonitored binding is handed out as the adapter itself, as
before. Monitoring is opt-in per binding because a "port" is also where configuration and infrastructure
are bound (`RoutesConfig`, a `String` path, a `DataSource`), and none of those are calls worth reporting —
a `DataSource` proxy would time `getConnection()`, which is pool checkout, not the query.

- **Three outcomes, three events — the command's own split, one layer out.** `PortCalled` (returned),
  `PortCallRejected` (a *business* exception: the port answered "no" — declined, not found; carries the
  exception type and message, no stack trace, counts against nothing, the counterpart of `CommandRejected`)
  and `PortCallFailed` (anything else: unreachable, timed out, an adapter bug; carries the whole `Failure`
  like `CommandFailed`). A `BusinessException` is a business exception; `PortMonitoring.businessExceptions(...)`
  adds the types a third-party client throws; a `PortUnavailableException` never is one, and declaring it or
  a supertype of it (`RuntimeException`) is refused — it would count outages as answers. The two layers agree
  by construction: a command letting a port's business exception through is `CommandRejected`, a failure
  `CommandFailed`
- **What the caller receives is exactly what the adapter threw.** The proxy unwraps the reflective
  `InvocationTargetException`, so a declared checked exception arrives as itself, never as an
  `UndeclaredThrowableException`. `equals`/`hashCode`/`toString` are the proxy's own and not reported, and a
  monitored port type must be an interface — `forPort` refuses a class, naming why
- **Who called is part of the event.** `PortCallerScope` is a thread-local the framework sets at every point
  it hands control to user code — a command's `execute` (and evaluation), an automation's
  `handle`/`onFailure`, a translator, a dispatcher, a read model's `when`, a live model read — restored when
  the component returns, so a live read inside a command is the read model's and the command's again after
  it. The event carries `caller` (`PortCaller(kind, name)`, kind a string so a newer kind does not break an
  older reader) and `slice` — the *caller's* slice, since a port is bound on the builder and belongs to none.
  The instance travels on the `x-instance-*` tags and the flow on `x-correlation-id`, from the caller's
  tracing, as on every kernel event.
- **A port a slice reaches from its `start...` methods is attributed to that slice.** That is where a
  slice wires its REST endpoints, and their calls run on request threads where no component is running —
  the ordinary shape of a membership or permission check made before a command is executed. Each slice's
  `start...` methods are handed a view of the context of their own — the context itself in every respect
  but `port(...)`, which hands out a proxy for that slice (one per slice and binding) whose calls report
  `PortCaller.slice(name)` and that slice whenever no component scope is active. So an endpoint is
  attributed whether it took the port when the slice started or looks it up per request through the
  context it was handed; a command executed through the same reference is still the command's, and a port
  taken from the built context by application code is `PortCaller.UNATTRIBUTED`. The alternative — a
  thread-local marking the slice being started — loses because it only covers a port taken during the
  start call, and endpoints routinely look their ports up per request. A context built on a class rather
  than an interface cannot be wrapped, so its slices get the context itself. These slices are
  deliberately not added to the `BoundedContextStarting` inventory, which is announced before any slice
  starts; the caller is on every call instead. Such a call has no component tracing, so it is reported
  under the tracing the edge bound to the request thread (`TracingScope`, see "Correlation ids"), which
  puts it in the same flow as the command the endpoint executes next; with none bound it is a flow of
  its own
- **Per call by default; summarized for a busy port.** Each per-call event is an append to the monitoring
  store on the caller's thread, so a port called per projected event would double the load.
  `PortMonitoring.summarized(interval)` condenses a port's calls into one `PortCallsSummarized` per port,
  method and caller per interval — counts per outcome, total and max time blocked, and a histogram over the
  fixed `PortLatencyBuckets` (fixed so histograms of windows and instances add up; percentiles do not);
  `perCall().summarizing(interval, "isMember")` does it for the hot methods only. Windows are aligned to the
  wall clock so instances line up; the reporter's thread exists only for a context that summarizes something
  and is created by `start()`; `stop()` and `terminate()` emit the unfinished window, before
  `BoundedContextStopped`. A failure on a summarized port is still emitted on its own — the first of each
  exception type per method and caller per window — and counted in the window
- **The duration is the call's and never the reporting's**: the clock stops before anything is emitted, and
  reporting is contained (the emitter and observer already are), so a failing monitoring store never fails a
  port call. The `BoundedContextObserver` sees every call as `Observation.PortCall`, nested under the
  operation that made it, whatever the mode
- **The proxy exists before the context does.** A slice takes its port during configuration, inside
  `build()`, before the emitter exists — so the registry makes the proxy at binding time and the builder
  attaches the reporter once it has one; until then a call passes through unreported. The same proxy is
  handed to every lookup, so the reference a slice kept is the one the running context reports on
- **`BoundedContextStarting.ports` is the inventory**: every binding, monitored or not, with the slices that
  asked for it while being configured — what a deployment depends on, announced before any call. `null` on an
  event written before contexts announced it
- **What a call consumed of a paid service travels with it: `PortCall.current().consumed(Consumption)`.** An
  adapter reports what the provider billed — `Consumption.of(provider, product)` with named quantities in the
  provider's own billing units (`input_tokens`, `segments`, `requests`), the served product when it differs from
  the one asked for (a fallback model), the provider's id for the call, a few low-cardinality attributes — and the
  framework puts it on the call's `PortCalled`/`PortCallRejected`/`PortCallFailed` (`consumption`), sums it per
  provider and billed product in `PortCallsSummarized`, and hands it to the observation through
  `Observation.Scope.consumed`, on the caller's thread before the scope completes, so a tracer puts it on the span
  and a metrics binding counts it. The proxy opens the `PortCall` around the adapter (`PortCall.open`, public so an
  adapter's own test can capture what it reports); outside a monitored call `current()` records nothing, so an
  adapter reports unconditionally. Several reports per call are kept (a retry, a fallback); a report from another
  thread goes through the handle taken on the calling thread; one arriving after the call ended is dropped with a
  WARN, never attached to a later call; a refusal is billed too, so an adapter reports before it throws.
  **The framework knows no kind of service**: a convention such as the model token names lives with whoever uses
  it (the plugins' `ModelConsumption`), and prices are no part of it — quantities only, checkable against the
  provider's invoice. The alternatives — the port's return type carrying the consumption, or an annotation saying
  where to find it — lose because a call that throws is billed too and has no return value, and because what a
  call costs is a property of one adapter rather than of the port every adapter implements. The `consumption`
  component is empty on an event stored before it existed, and the events keep their earlier constructors.
  `PortConsumptionTest` pins every outcome, several reports and another thread, the summed window per billed
  product, the observer, an unmonitored binding, a late report and the round trip through a monitoring stream;
  `ConsumptionTest` in the api module the value and the handle
- **Not in this phase:** a circuit breaker and a `CommandUnavailable` outcome for a `PortUnavailableException`.
  `PortUnavailableException` exists already so an adapter's own "cannot reach" exception can extend it and be
  matched by type — by an automation's `onFailure` to retry, and by an HTTP binding to answer `503`
- `MonitoredPortTest` pins every outcome (return, null, default method, business exception, declared type and
  subtype, undeclared type, runtime failure, `PortUnavailableException`, checked exception, `Error`), that the
  caller receives the adapter's own throwable, the binding checks, the inventory, the caller per component kind
  with its slice and flow, the slice a port was handed to when started (and a component still winning over
  it), nested scopes, summarized counting and first-failure emission, the observer and its
  nesting, a throwing and a slow listener, and the round trip of every shape through a monitoring stream.
  `PortMonitoringTest`, `PortLatencyBucketsTest` and `PortSummaryWindowTest` pin the rules below the context

## Event Modeling Core Templates

The framework supports the 4 Event Modeling patterns:

1. **State Change**: Trigger → Command → Event
2. **State View**: Events → ReadModel → UI/API
3. **Automation**: Events → TodoList → Processor → Command → Event, or as a policy: Event → Processor (Policy) → Command → Event
4. **Translation**: External Event → Processor → Command → Event

## Naming Conventions

**Classes:**
- Commands: `*Command` (e.g., `OpenAccountCommand`)
- ReadModels: `*ReadModel` (e.g., `AccountDetailsReadModel`)
- Automations: `*Automation` (e.g., `ProcessPaymentAutomation`); policies: `*Policy` (e.g., `CancelSubscriptionsOfCancelledSessionPolicy`)
- Feature slices: `*FeatureSlice` (e.g., `OpenAccountFeatureSlice`), implementing `Slice<Context>` directly
- Bounded context interfaces: Short names extending `BoundedContext<D,I,O>` (e.g., `Banking`, `OrderProcessing`)
- Domain model: Often named `*Domain` (e.g., `BankingDomain`)

**Events:**
- Past-tense records (e.g., `AccountOpened`, `MoneyDeposited`)
- Typically defined as sealed interfaces with record implementations
- The stored type name is the record's simple name unless the record declares an eventstore
  `@EventName`, which is the way out of a rename or of two contexts sharing a simple name in one
  store. Everywhere the framework names an event — the event types its observations carry, the monitoring
  events, its log lines — it resolves the name through `EventType.of(eventClass)`, never through
  `getSimpleName()`, so what a dashboard shows for a command's raised events is the name the store
  holds them under

**Packages:**
- Root: `org.sliceworkz.eventmodeling.*`
- Examples: `org.sliceworkz.eventmodeling.examples.{domain}`
- Features: `org.sliceworkz.eventmodeling.examples.{domain}.features.{featurename}`

## Testing Approach

**Test Module:**
- `sliceworkz-eventmodeling-tests`: the framework's integration tests, run against every event storage the eventstore ships

**Running against every backend:**
The suite builds on `sliceworkz-eventstore-testing`, the eventstore's published test support:
- A scenario that must hold whatever the storage is is annotated `@ForEachBackend` instead of `@Test`. It runs once per registered `EventStoreBackend`, and each invocation is reported under the backend that produced it (`myScenario [postgres:18]`)
- The backend set is data, not code: `src/test/resources/META-INF/services/org.sliceworkz.eventstore.testing.EventStoreBackend` lists `InMemoryBackend`, `InMemoryFsBackend`, `Postgres17Backend`, `Postgres18Backend`. Adding a storage to the matrix is a line in that file and nothing else
- A plain `@Test` runs once against the in-memory store. Use it when the scenario is about the framework rather than about storage behaviour (duplicate-name validation, listener wiring), so it does not cost a container run per backend
- Skip the containers in a local run: `mvn test -Deventstore.testing.backends=inmem`

**Base Classes:**
- `org.sliceworkz.eventmodeling.mock.boundedcontext.AbstractBoundedContextTest` extends the eventstore's `AbstractEventStoreTest`, so it owns the storage lifecycle (fresh empty store per test) and the bounded-context release. Subclasses reach the store through `eventStorage()` and must not build one themselves. The release *terminates* the context rather than stopping it, because terminating is what closes the `EventStore` the context built and drains its processor threads — see "Shutdown — who closes what" below
- Framework users extend the base test classes published in `sliceworkz-eventmodeling-testing` (`CommandTest`, `AggregateTest`, `LiveModelTest` — with `InboundLiveModelTest` and `OutboundLiveModelTest` for a read model over the inbound or outbound stream — `CachingReadModelTest`, `AutomationTest`, `PolicyTest`, `TranslatorTest`, `PublisherTest`, `DispatcherTest`, `SqlReadModelTest`)
- `CommandTest` asserts a rejection's message with `businessError(BusinessMessage)` (code, arguments and
  fallback as a whole), and tests business rules with `as(actor)` (seeded events and the execution carry the actor),
  `whenEvaluated(command).thenEvaluation()` (fails if anything was appended) and
  `then().rulesViolated()`, both handing out `EvaluationAssertions`
- Use JUnit 5 (Jupiter)

**The other half of the patterns is served too — automations, translators and dispatchers have published
bases, all synchronous and deterministic:**
- `AutomationTest` is given/expectTodoItems/whenBatchRuns/then over an `Automation` and its todo list. It
  runs the production batch loop (`AutomationBatch`, see the Automations section) over a real
  `AutomationContext` on a built-but-unstarted context, projects the todo list itself with an eventstore
  `Projector`, and deliberately projects *before* a batch and never after — so a batch's events reach the
  todo list at the start of the next round, exactly as deployed, and `whenItemsAreRedelivered()` (the
  same round without the catch-up) makes the crash-between-append-and-bookmark case a one-line test:
  `.whenItemsAreRedelivered().noEvents()` proves the item-derived idempotency keys. The automation and
  its todo list are **never registered on the builder** — a registered automation runs on a real
  processor thread that would race the synchronous rounds
- `PolicyTest` drives a policy over seeded domain events through `Reaction`, the code a deployed policy's
  processor runs, the command executed by the test's own bounded context so it decides on its decision
  models over the seeded history. `whenReacting()` hands over what it has not seen yet, `whenRedelivered()`
  everything again — where a correct policy raises nothing. A rejection stops the round as a stall does
  (`.rejected(message)`), unless `onRejection()` answers `SKIP`. Never registered either; the registered path
  is `PolicyModuleTest`'s
- `TranslatorTest` registers the translators and rides the synchronous `translate()` path; every test
  additionally asserts the inbound event was not persisted, which is that path's contract. The async
  `incoming()` path stays with `InboundModuleTest`
- `PublisherTest` drives a publisher over seeded domain events through `Publication`, the code a
  deployed publisher's processor runs, reading its live read models bounded as a deployment bounds them
  (constructed with `LiveModelConstructors`, projected with `runUntil`, no registration needed).
  `whenPublished()` hands over what it has not seen yet; `whenRepublished()` hands everything over again
  — the redelivery case, where a correct publisher appends nothing. Never registered either; the
  registered path is `PublisherModuleTest`'s and `DispatcherDeliveryTest`'s
- `DispatcherTest` drives a dispatcher as the projection it is, over the outbound stream — `given(...)`
  seeds outbound events as fixture data, and the two dispatch verbs make redelivery first-class: `whenDispatched()` keeps its cursor (a second round
  delivers only what is new), `whenRedeliveredFromTheStart()` is the lost-bookmark case. The dispatcher
  is never registered either; the registered path is `DispatcherDeliveryTest`'s
- Worked examples to point users at: `ExecutePaymentAutomationTest` and `PaymentsToExecuteTodoListTest`
  in `sliceworkz-eventmodeling-examples` cover every `onFailure` branch of the payments reference
  automation deterministically — no Awaitility, no sleeps; deferred retries are tested by seeding the
  `PaymentAttemptFailed` history with an already-elapsed due time rather than waiting one out
- Each base has its own `...RunsOnEveryBackendTest` in `sliceworkz-eventmodeling-tests`
  (`AutomationTestRunsOnEveryBackendTest`, `PolicyTestRunsOnEveryBackendTest`, `TranslatorTestRunsOnEveryBackendTest`, `PublisherTestRunsOnEveryBackendTest`,
  `DispatcherTestRunsOnEveryBackendTest`), same rationale as the command/live-model ones below — and they
  also pin that the streams behind `inboundEventStreamId()`/`outboundEventStreamId()` are the ones the
  context writes to. Those helpers derive the ids from `BoundedContextStreams`, as the builder does

**The published base classes run the same matrix, and that is the point of them being the same mechanism:**
- `sliceworkz-eventmodeling-testing`'s `AbstractBoundedContextTest` — the base of `CommandTest`,
  `AggregateTest` and `LiveModelTest` — extends the eventstore's `AbstractEventStoreTest`, exactly as
  this suite's own `mock.boundedcontext.AbstractBoundedContextTest` does. So a user annotates a scenario
  `@ForEachBackend` and it runs against every `EventStoreBackend` they registered, and a plain `@Test`
  runs once against the in-memory store. Same annotations, same service file, same
  `-Deventstore.testing.backends=` narrowing as here
- **It used to build an `InMemoryEventStorage` of its own**, which made the framework's matrix
  unreachable from outside this repository: a user testing a command against the PostgreSQL they deploy
  on had to abandon the base classes and wire a bounded context by hand. The two base classes had drifted
  into different mechanisms, and only the unpublished one could reach the backends — the storage-specific
  outcomes these tests exist to catch (DCB conflicts under a real advisory lock, tag round trips through
  `text[]`, ordering where position and transaction disagree) were the ones a user could not reach
- **A plain `@Test` behaves exactly as before**, deliberately: `createEventStorage()` falls back to the
  in-memory store when no backend is bound, so every test written against these classes keeps running
  with nothing to change, and `@ForEachBackend` is the opt-in
- What a user still has to supply is what this module supplies too — the service file plus the storage
  the named backends build on (`sliceworkz-eventstore-infra-postgres` and friends are `<optional>` in
  `sliceworkz-eventstore-testing`, so they are not inherited). `InMemoryBackend` needs nothing further.
  See `sliceworkz-eventmodeling-testing/README.md`
- `CommandTestRunsOnEveryBackendTest` and `LiveModelTestRunsOnEveryBackendTest` are this repository's
  copy of what a user gets: they extend the *published* bases, run `@ForEachBackend` over the whole
  matrix, and keep one plain `@Test` to pin the in-memory default. Without the wiring they would run
  in-memory only — which is precisely the failure that went unnoticed, since nothing about a green
  in-memory run says the other backends were never asked

**A failure is asserted by type, and the evidence for one goes into the assertion:**
- **`businessError(message)` is the assertion to reach for on a rule**, on `CommandTest`,
  `AggregateTest` and `TranslatorTest` alike, with `error(Class)` and `error(Class, message)` beside
  it for every other type. Without them the only assertion was `error(message)`, comparing message
  text — so the one distinction WHERE-VALIDATIONS-GO.md asks a command to keep, a `BusinessException`
  rejection against an `IllegalStateException` bug, was inexpressible through the harness: the
  banking example had to drop out of it and call `kernel().execute` inside an `assertThrows` to hold
  `WithdrawCommand` to its own rule. `error(message)` stays as it was, judging the **root cause**'s
  message, which is what makes it useful across the wrapping the framework does on some paths
- **A type assertion judges the throwable that came out of the execution**, exactly as a `catch`
  block in application code would see it, and deliberately does not search the cause chain. A rule
  judged inside a decision model arrives wrapped by the projector and is reported by the kernel as a
  `CommandFailed` rather than a `CommandRejected` (see "A business rejection and a failure are two
  events" above), so an assertion that accepted a wrapped `BusinessException` would pass for exactly
  the shape the framework treats as misplaced. The alternative — matching anywhere in the chain —
  loses for that reason, and buys little: the failure message renders the whole chain, so a wrapped
  exception is plain to see and is asserted on by naming the wrapper
- **Nothing is written to the console, and a null message is compared rather than dereferenced.**
  Both are the kind of thing a test library gets wrong quietly. The message comparison went through
  `rootCause(e).getMessage().equals(expected)`, so a root cause with no message — a bare
  `NullPointerException` — made the harness fail with an NPE of its own where an assertion failure
  was due; and the failure message printed the *thrown* exception's message while comparing the
  *root cause*'s, so a mismatch named a string the assertion had never looked at. The produced
  events and the unexpected throwable now travel in the assertion message and as the failure's
  cause, rather than through `System.out` and `printStackTrace()`, where a report that keeps only
  assertions loses them
- **The three bases share one copy of it**, `CaughtError` in the testing module — they had three
  verbatim copies of the same broken comparison, which is how all three came to be wrong in the same
  three ways. `CommandTestErrorAssertionsTest` pins each of them, asserting on the
  `AssertionFailedError` the harness raises rather than on a passing assertion, since a message that
  names the wrong string is invisible to a test that only ever sees the assertion succeed

## EventStore Integration

The framework depends on the separate `sliceworkz-eventstore` library:

**Key Concepts:**
- `EventStorage`: SPI for persistence (PostgreSQL, in-memory)
- `EventStore`: Main API, built on a storage with `EventStore.on(storage).build()` (`EventStoreFactory`
  is the SPI behind it, and nothing application code needs to name)
- `EventStream`: Typed event stream for bounded context
- `EventQuery`: Query events with filters
- `EventReference`: Pointer to specific event by ID

**Creating EventStore:**
```java
EventStorage storage = InMemoryEventStorage.newBuilder().build();
EventStore eventStore = EventStore.on(storage).build();
```

**What the eventstore puts on the classpath, and what this project declares itself.** The eventstore
api carries SLF4J and no metrics library and no Jackson proper: its serde is Jackson 3 (`tools.jackson.*`),
which arrives with its impl and backends, and the one Jackson 2 artifact its api names —
`jackson-annotations`, shared by Jackson 2 and Jackson 3 — is optional there. So a module here that
imports Jackson declares it: the api declares `jackson-annotations` (optional, for the
`@JsonIgnoreProperties`/`@JsonSetter` on `BoundedContextEvent` and `ManagementInstruction`, which a
JVM ignores when the type is absent) and the testing module declares `jackson-databind`. The parent
pom manages both at the versions the eventstore's parent pom does, so the two agree on a consumer's
classpath. An `Event.timestamp()` is an `Instant` (the moment the store persisted the event, on the
storage's clock), as are `Bookmark.updatedAt` and the timestamps of `StoredEvent` and `EventToImport`.

**EventStream Usage:**
```java
EventStream<DomainEvent> stream = eventStore.getEventStream(
    BoundedContextStreams.domain("context-name"),
    DomainEvent.class
);
```

**Where a bounded context keeps its events is published, and application code does not go there.**
A context runs on one stream per kind of event under its own name — `BoundedContextStreams.domain(name)`,
`.inbound(name)`, `.outbound(name)`, with the purposes as constants beside them — and
`BoundedContextBuilderImpl` builds its streams from the same helper, so the layout is written once.
It is public because it is wire format with readers outside the context: the dashboard, the
benchmark's progress tracking, and tests asserting on what a command appended. None of them holds a
built context, and tooling usually runs in another process, so the layout is a function of the
context's *name* rather than something to ask a live context. `BoundedContextStreamsTest` in the api
module is the one place the literals are written out in a test; everything else derives them.
- **There is deliberately no stream access on the bounded context.** Every reason application code
  has to reach its events is served by something that carries a bookmark, a lease, retry and the
  lifecycle events that say it is working: commands and aggregates to decide, read models to read
  (with `published()`/`ReadModelResult.upTo()` to prove one includes the caller's own write), a todo
  list and an automation to react, a translator for what comes in, a dispatcher for what goes out.
  The alternative — a capability handing out a read handle on the context's streams — loses because
  it invites the hand-rolled version of each: a subscription on a raw stream misses whatever is
  appended while the process is down (the store replays no notification), runs on every instance, and
  is not retried when it throws. And a caller that needs something a command decided, such as a
  minted id, gets it from a `CommandWithResult` rather than by reading the event back out of the
  stream by the reference a plain command returns — the examples' `OpenAccountWithResultCommand` and
  `OpenBankAccountCommand` are that shape

**Shutdown — who closes what:**

`EventStorage` and `EventStore` are `AutoCloseable`, and closing them releases real resources
(the Postgres backend's LISTEN/NOTIFY monitor threads and their connections; a store's notification
executors). Ownership decides who closes which:

- The bounded context builds its own `EventStore` over the storage it is given, and closes that store
  on `terminate()`. It never closes the storage: that came from outside, one storage can back several
  contexts, and it usually outlives them.
- The storage is the caller's to close, after terminating every context on it. Anything the caller
  supplied to the storage (a DataSource, say) is closed after the storage, not before.
- A bounded context also terminates itself from a JVM shutdown hook, so a process that just exits
  strands nothing. Terminating explicitly is what an application or test that outlives its context
  must do — and it deregisters that hook, so the context can be collected.
- Operations on a closed storage — or on streams from a closed store — throw
  `EventStorageClosedException` rather than quietly reading on, since a projector whose notifications
  have stopped would otherwise stall unnoticed.

```java
EventStorage storage = PostgresEventStorage.newBuilder().dataSource(pool).build();
Banking bc = BoundedContext.newBuilder(Banking.class).eventStorage(storage)/* ... */.build();
bc.start();
...
bc.terminate();   // closes the store the context built; storage untouched
storage.close();  // ours to close, once no context is running on it
pool.close();     // supplied by us, so closed after the storage
```

### Personal data: `Shreddable` values and erasure

A record component declared `Shreddable<T>` is bound to a `DataSubject`, encrypted on append under the
key held for that subject, and stored as a sealed envelope inside the ordinary payload. Erasing the
subject destroys those keys; nothing in the event log is written.

```java
record TransferMade(
        String transferId, Money amount,
        String fromCustomerId,              // pseudonymous — survives erasure, still queryable
        Shreddable<PartyDetails> from,      // payer's data, payer's key
        Shreddable<PartyDetails> to         // payee's data, payee's key
) implements PaymentEvent { }

Payments payments = BoundedContext.newBuilder(Payments.class)
        .eventStorage(storage)
        .shredding(PostgresShreddingKeyStore.on(dataSource, "acme_"))   // that is the whole setup
        .build();

payments.erase("customer", "alice-42", ErasureReason.of("GDPR art.17 request #4711"));
```

- **`shredding(...)` is the only configuration.** The shipped AES-256-GCM codec is applied for you, so
  the choice is only *where the keys live*: `PostgresShreddingKeyStore.on(dataSource, prefix)` in
  production, `new InMemoryFsShreddingKeyStore(dir)` beside file-backed events, or
  `new InMemoryShreddingKeyStore()` for development. `shredding(ShreddingCodec)` is the seam for taking
  over the cryptography as well, for a codec that keeps keys inside an HSM.
- **The codec travels with the storage, so a storage built with `.shredding(...)` needs nothing
  repeated on the context.** `EventStorage.shreddingCodec()` answers what a storage builder was given,
  and a context built without `shredding(...)` of its own takes it — `BoundedContextBuilderImpl`
  builds its store through `EventStore.on(storage)` and calls `.shredding(codec)` only when it was
  given one, and a builder left without a codec uses the storage's. A codec given
  on the context wins, which is how a context reads a narrower view than the storage's codec unlocks
  (a restricted or withholding codec on a storage whose codec holds every key).
  `ShreddingCarriedByTheStorageTest` pins both halves
- **With neither, a domain event declaring a `Shreddable` cannot be registered**, so the context fails
  at startup rather than storing personal data in the clear with no key to destroy.
- **`erase(type, id, reason)` erases the person; `eraseCategory(subject, reason)` erases one
  category** — the same two shapes, under the same names, as the eventstore's `EventStore`, which the
  context delegates to. The plain name is the whole-person erasure because that is what a request to
  be forgotten asks for: it takes no category, so it cannot be narrowed by accident, and answers a
  `SubjectErasureReport` with one `ErasureReport` per category that held live keys. A `DataSubject`
  always names a category (`DataSubject.of(type, id)` is the `default` one), and `eraseCategory`
  destroys the keys of that category only — right for a request scoped to one category, and wrong for
  a request to be forgotten, where a category left readable is an erasure reported as done and not
  performed, which is why that erasure carries the qualifier.
  `BoundedContextShreddingTest.erasingAPersonReachesEveryCategoryWhereErasingASubjectReachesOne`
  pins the difference
- **The framework is otherwise untouched.** Commands, projectors, automations, translators and
  dispatchers see a `Shreddable` as an ordinary payload value. There is nothing to configure per slice.
- **The key store stays yours**, exactly like the storage: `terminate()` closes the store the context
  built and nothing else.
- **Where the ciphertext is kept is the storage's setting** (`ShreddableValuePlacement`, `DETACHED` by
  default: beside the event, deleted on erasure after its key is destroyed; or `EMBEDDED`, see the
  eventstore's `shredding.md`), and
  the context announces it: `BoundedContextStarting.shreddableValues` is a `ShreddableValueSettings(shredding,
  placement)` — whether the context's store seals values at all (a codec given to the context or carried
  by the storage), and the placement by name. A reader such as the dashboard learns the setting from the
  deployment itself, never from a storage it built over the same database with settings of its own,
  which is the alternative and loses because nothing keeps the two in step. `null` on an event stored
  before it existed. `ShreddableValueAnnouncementTest` pins it

**Read models are not erased, and this is the part that needs a decision per application.** A read model
holds its own copy of whatever a projection wrote into it, and projections hold bookmarks, so nothing
re-reads the affected events. After an erasure the event log is compliant immediately and a read model
that stored personal data still holds it, in full, until it is rebuilt — a rebuild replays the events
and now reads those values as shredded. Either keep personal data out of read models and read it through
the events, or rebuild the affected read models as part of handling the request. Nothing in the
framework notices an erasure on its own.

**In tests, shredding is always on.** `AbstractBoundedContextTest` wires an in-memory key store (or the
backend's own under `@ForEachBackend`) into both the context and the store behind `domainStream()`, so a
domain event carrying personal data works with no setup and a test can assert on an erasure through
`shreddingKeyStore()`. `BoundedContextShreddingTest` is the worked example.

### Observability — `BoundedContextObserver`, and no metrics library

**The framework reports what it does to a `BoundedContextObserver`, in its own terms, and names no
metrics or tracing library** — the same move the eventstore made with `EventStoreObserver`, one layer
up and shaped the same way. `.observer(o)` on the builder; `BoundedContextObserver.NOOP` is the default,
so observation is opt-in. An application that wants meters or spans binds the library it uses by
providing an observer (a Micrometer binding belongs outside this repository, beside the eventstore's).
An enforcer rule in the root pom fails the build if Micrometer reaches any module, in any scope. The
alternative — keeping `meterRegistry(...)` — loses for the reason the eventstore's CLAUDE.md gives: a
meter API can only express meters, where a tracer needs to know where an operation starts and ends and
what it answered, which is what an observation is.

- **An operation is a scope**, exactly as in the eventstore: `start(Observation)` on the caller's thread
  before the operation does anything, then exactly one of `completed(Outcome)`/`failed(Throwable)`, then
  `close()` in a `finally`, all on that thread — so a span made current in `start` has the event store's
  own observations (and the framework's nested ones) beneath it with nothing propagated. The durations
  are the observer's to measure; no outcome carries one
- **The operations** (`Observation` is sealed): `CommandExecution` (with the caller's `Tracing`), `CommandEvaluation` (a preview, nothing appended), `ProvidedEvent`, `IncomingEvent`, `Translation` (the
  interactive `translate`) with a `TranslatorInvocation` per translator nested inside, the async
  `TranslatorInvocation` on the processor thread, `Dispatch`, `ReadModelBatch` with a `ReadModelUpdate`
  per event nested inside, `LiveModelRead`, `AggregateLoad`, `AggregateAppend`, `SnapshotLoad`/
  `SnapshotSave` (nested in the load or read they belong to), `AutomationRun` (whose handlings'
  commands and provided events nest inside it) and `PortCall` — one call through a monitored port,
  started on the caller's thread before the adapter runs, so it nests under whatever made the call (a
  command execution, an automation run, a read model update) and a tracer gets the port as a child span.
  It carries the port, qualification, method, the `PortCaller` and the caller's `Tracing` (null for an
  unattributed call), and is observed for **every** call whatever the binding's mode: summarizing
  decides what reaches the monitoring stream, never what the observer sees. Each of the others replaces meters the framework used to register:
  the command counter and timer and the per-event `domain.event` counters, the `provided`/`inbound`/
  `translate` event counters, the translator and dispatcher counters and timers, the read model
  `ec.*` meters, the live model render meters, the aggregate load meters, the snapshot meters and the
  automation batch meters
- **What a command decided on is told apart from how it ended: `Scope.decided(Decision)`**, once, before
  `completed`/`failed`, for an execution and an evaluation alike: its decision models with what each streamed and
  handled, the boundary its append is checked against and the head it was pinned at, the idempotency key, the
  events it raised with their tags (and reference, when stored) and the violated rules. No payload and no personal
  data. The alternative — components on the outcomes — loses because the same facts belong to a rejection, a
  conflict and a failure too. Skipped for a context nobody observes
- **A read of a registered read model is a `RegisteredRead`** (answering how far it is projected where the read
  model says so), and **a todo item an `AutomationItem`** nested in its `AutomationRun`, under the item's own flow
- **A completion is an answer, not only a success** — the same split the `BoundedContextEvent`s make. A
  command answers `Executed` (raised per type, and what was appended — empty for a swallowed idempotent
  repeat), `Conflicted` (the DCB outcome) or `Rejected` (a `BusinessException`); an aggregate append
  answers `Appended` or `Conflicted`; a port call `PortReturned`, or `PortRejected` for a business
  exception — the port's "no", an answer like a command's rejection, with its type and message; a read model batch `Projected` or `Cancelled`; a snapshot load
  `SnapshotFound` or `SnapshotMissed` with the `MissReason` — the version-mismatch visibility the miss
  meter used to give. `failed` is for an operation that could not answer, with the throwable the caller
  receives
- **Where an operation runs per stored event on a processor's thread** (`ReadModelUpdate`, `Dispatch`)
  the observation carries the `Event`, and `Tracing.readFrom(event)` gives its flow; where it runs for a
  caller, it carries the caller's `Tracing`. The per-event channel tag the meters carried was the
  processor's own constant channel on those paths, so nothing is lost
- **Contained, like the eventstore's**: the builder wraps the observer in
  `BoundedContextObserver.contained(...)` once, so a throw (a `RuntimeException`, or a `LinkageError`
  from a binding whose library is missing) is logged — ERROR once, DEBUG after — and never reaches the
  work. `listenerFailed(context, event, failure)` replaces the `listener.failure` meter
- **Two observers, two layers.** The event store the context builds reports to an `EventStoreObserver`:
  the storage's own by default (a storage builder's `.observer(...)`), or `.eventStoreObserver(o)` on the
  context builder, which wins — the same precedence as the shredding codec. `meterRegistry(...)` and
  `meterOptions(...)` are gone: bounding a high-cardinality stream purpose is the metrics binding's
  concern now, where the tag value is chosen. `ProjectorProcessor` names each projector
  (`Projector.Builder.named(...)`) after its component's `ProcessorIdentification.id()`, so the store's
  `ProjectorBatch` observations carry the read model, translator or dispatcher name — not the adapter
  class wrapping it, which is what the eventstore would otherwise report every one of them under.
  `ProjectorBatchNamingTest` pins it
- **Cardinality is the observer's concern.** Names (commands, read models, event types) are bounded by
  the code; `Tracing`, aggregate identities and snapshot keys are data, which a metrics binding must not
  turn into tags unbounded
- `RecordingBoundedContextObserver`, published in `sliceworkz-eventmodeling-testing`, records every scope
  with its parent and checks the scope contract (`violations()`); `BoundedContextObservationTest` pins
  every kind end to end and that the contract was kept, `AggregateObservationTest`,
  `AggregateSnapshotObservationTest` and `LiveModelSnapshotObservationTest` the aggregate and snapshot
  paths, `MonitoredPortTest.theObserverSeesEveryCallNestedInTheOperationThatMadeIt` the port calls (all
  three endings, the nesting under a command, on a summarized port), `PortConsumptionTest` what a call consumed, `BoundedContextListenerFailureTest` the listener failures, and `ContainedObserverTest` in the api
  module the containment

## Important Design Principles

1. **ServiceLoader discovery**: Implementation classes are discovered via ServiceLoader, not direct instantiation
2. **Sealed interfaces for events**: Use sealed interfaces for type-safe event hierarchies
3. **Immutable events**: Events are records and immutable
4. **Package scanning**: Feature slices discovered by scanning rootPackage for `@FeatureSlice`
5. **Builder pattern**: Bounded contexts created via fluent builder API
6. **Instance-based**: All operations tied to an Instance (deployment/tenant identifier)

## License

Project uses LGPL-3.0 license with headers enforced via mycila license plugin during package phase.

## Code scanning (Semgrep CE)

CI's `code-scan` job scans every push and pull request with the Software Factory's code scan, from its copy in
`.github/actions/code-scan/` (`.github/code-scan.yaml`, [CODE-SCANNING.md](CODE-SCANNING.md)); a finding of severity error fails it, which stops a pull request merging into `develop`, and it hands its findings to GitHub code scanning. The copy is replaced by the Software Factory's pull
requests and never edited here. A finding is fixed, or suppressed on its line with `nosemgrep: <rule id> -- <reason>`;
a rule left out goes in `.github/code-scan.yaml` with its reason, and in the table in CODE-SCANNING.md. Never a
`nosemgrep` without a rule id and a reason: the scan reports one as an error.

## Known vulnerabilities (Grype)

CI, *Release 2 · Tag* (before it tags) and the release workflow scan the SBOMs listed in
`.github/vulnerability-scan/targets` with `.github/vulnerability-scan/scan.sh`. A High or Critical vulnerability
with a fix available fails CI and stops a release before its version is set; the release workflow only
reports. Decisions on findings are statements in `.vex/openvex.json` (OpenVEX): `not_affected` with a
justification and an impact statement, or `affected` with an action statement for an emergency release.
**The procedure is [SECURITY-RELEASES.md](SECURITY-RELEASES.md)**; follow it when a scan fails, and keep it in
step when the scan changes. A statement names the vulnerability by the id the scan reports (`GHSA-…`, not the
CVE number) and the package by its purl with version.

Every morning `rescan-releases.yaml` scans the latest release of each `release/X.Y` branch again (`.github/vulnerability-scan/rescan-releases.py`) and opens an issue, "Known vulnerabilities in <repo> <version>", for a blocking finding, closing it once it is fixed or the release is replaced. `scan.sh` and `rescan-releases.py` are identical in eventstore, eventmodeling, dashboard, plugins and modeler: change them in all five. **[SUPPLY-CHAIN.md](SUPPLY-CHAIN.md)** explains the whole of it (SBOMs, scans, re-scan, Dependabot, the setup outside the code and the decisions behind it); keep it in step with any change to them.

## Release notes

*Release 2 · Tag* writes the notes of every release with a language model, from the facts since the previous release,
on top of `RELEASE-NOTES.md` on the release branch, and *Release 3 · Publish* puts them on the GitHub release
(sliceworkz/software-factory, `docs/release-notes.md`). `.github/release-notes/` is a copy of the Software Factory's
`release_notes/`, checked against its manifest: never edit it here, where it refuses to run once changed; change it
there and replace the copy. `RELEASE-NOTES.md` lives on release branches only.
