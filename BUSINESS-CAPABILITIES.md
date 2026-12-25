# What a slice offers the outside world

Your own screens use every slice, each as far as the user's role allows. Somebody else's program, or an AI agent, should
reach only what you meant them to. That is a decision per slice, so the slice says it:

```java
@FeatureSlice ( chapter = "Odometer" )
public class CurrentMileageFeatureSlice implements Slice<VehicleCare> {

    @Override
    public void configureQuery ( BoundedContextBuilder<VehicleCare> builder ) {
        builder.capability().forPersons(API).forIntegrations(API).forAgents(API, MCP);
        builder.readmodel(CurrentMileageReadModel.class).live();
    }
}
```

**A slice that says nothing is offered to nobody.** Forgetting it closes a door, never opens one.

## To whom, and through what

| | who that is | `API` | `MCP` |
|---|---|---|---|
| `forPersons` | a person with a key, or an AI agent of their own; what they do is their act | yes | yes |
| `forIntegrations` | a program linked to an organisation, belonging to nobody | yes | no: a program uses the API |
| `forAgents` | an AI agent working for an organisation, with nobody beside it | yes | yes |

Ask it per slice. *My Vehicles* means nothing to a program, so it is for persons. A nightly planning agent may propose,
so that slice is for agents. Erasing a person is for nobody.

## What the framework does with it

It records it, checks it and says which component belongs to it. **It opens nothing**: serving an API or an MCP server,
issuing keys and deciding what a key may use belong to what is built on it.

```java
context.businessCapabilities();                          // everything declared on this instance, by id
context.businessCapabilityOf(endpointHandler.getClass()) // Optional<BusinessCapability>
```

- **A component belongs to the slice in its own package**, as commands are attributed to slices. An endpoint written as
  `this::get` is a class of the package it is written in. A component in any other package, a sub-package included,
  belongs to none, so it stays closed.
- **Hence a slice that offers something has its package to itself.** `build()` refuses one sharing it with another slice,
  deployed or not, since what one offers would open the other.
- **Declare it in the aspect that serves it.** An instance running only queries never configures the command side, and so
  does not know what is declared there.
- It is announced on `BoundedContextStarting.businessCapabilities`, so an observer sees what a deployment offers. `null`
  there is an event from before slices could say so, not an empty list.

## The id is wire format

`vehicle-care/current-mileage`: the bounded context's interface and the slice's name, in kebab case. Keys name it, so it
has to stay. After renaming a slice, keep the old one:

```java
builder.capability().id("current-mileage").forPersons(API);
```

The chapter is no part of it. Renaming the bounded context's interface changes the ids of all its slices, so set nothing
in motion there without changing the keys too.

## A call made with a key

Whoever checks the key binds a tracing naming it for the time of the call:

```java
TracingScope.run(Tracing.actorAndChannel(serviceAccountId, null)
        .through(Entry.api("fleet-data/v1")).key(keyId, Caller.INTEGRATION), () -> ...);
```

- **Every event it raises carries `x-key-id`**, so "what did this key do" is a tag query. The id only, never the key, and
  not its name either: people write their own name in it, and a tag cannot be erased.
- **It overrides no business rule**, whatever the command allows. The violated rule comes back as blocking, with a reason
  saying a person has to do it, from `execute` and `evaluate` alike. See [Business rules](BUSINESS-RULES.md), section 5.
- **A person's own agent may override with its key** (`Caller.PERSONS_AGENT`): it can ask that person first.
- **`x-caller` says who called**: a person's own program, a person's agent, an integration or an organisation's agent.
- A step that reacts to such an event later, an automation or a policy, is not made with the key and does not carry it.
- **`x-entered-through` names the application it came in through**, `API/fleet-data/v1`, `MCP/fines-desk` or
  `UI/back-office` for a screen, and every later step of the flow does carry that: "what came in through this API, and
  what came of it" is one tag query. A to-do item hands it on as it hands on the correlation id
  (`CorrelatedTodoItem.enteredThrough()`).

## Not the capabilities of a bounded context

`ApplicationCapabilities`, `OperationsCapabilities` and the others are what the holder of a reference to a context may
call ([Who may do what](WHO-MAY-DO-WHAT.md)). A `BusinessCapability` is what a slice offers the world.

## Rejected alternatives

- **An attribute of `@FeatureSlice`.** The annotation holds only its chapter; what a slice consists of is registered on
  the builder, where a mistake is found together with the others.
- **Naming the APIs and MCP servers in the slice.** One slice is in several, and which ones is a decision about an API.
  Those list the ids of what they offer.
- **Deriving it from the user roles of an endpoint.** A role says what a person may do on a screen, not whether a program
  should.
- **Accepting a slice that shares its package.** The endpoints of the two cannot be told apart, and the mistake would show
  only as an open door.
