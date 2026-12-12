# Partitioned automations

The rules are in the Automations section of `CLAUDE.md`; this file holds the reasons and the rejected
alternatives.

## The problem

An automation is one processor on one elected leader, and the next todo item is only handled once the
current one returned. That is what makes the order `streamItems` defines mean anything, and it caps an
automation at one item at a time in the whole deployment. Work that calls a slow external service (a
language model taking a minute per call, a payment gateway) needs several items in flight at once.

## The design: a fixed number of partitions, each a processor of its own

`Automation.partitions()` declares a count; each partition is a processor with its own bookmark and its
own lease, named `<automation>~<index>of<count>`, taking the items whose key hashes into it. Everything
that makes one automation safe — the lease, the catch-up guard on its own bookmark, the barrier at the
stream head when it starts, the backoff, the operator surface — applies per partition unchanged, because
a partition *is* an automation processor. Nothing new coordinates them, since they share nothing but the
todo list they read.

- **The key comes from the item** (`PartitionedTodoItem`): the application knows what must stay ordered
  with what (a customer, an account, a screen), and the framework cannot guess it.
- **The hash is fixed**: SHA-256 of the key, first four bytes, modulo the count. It is wire format: which
  partition covers an item decides which bookmark and lease guard it, so two instances must agree on it,
  and it must not depend on `String.hashCode` or anything else a JVM may change.
- **Powers of two**, so that doubling the count splits each partition in two and mixes none.

## Why the count is fixed per layout, and what a change costs

A partition's identity contains the count, so a change of the count is a new set of processors with new
bookmarks and new leases. That makes a change trivially safe when done with the automation stopped
everywhere — a new partition starts with no bookmark, which for an automation means nothing to wait for,
and the barrier at the stream head makes it see what the old layout already resolved — and unsafe while
the old layout runs, since nothing about one layout's leases keeps the other off the same items.

The alternatives lose:

- **Keys assigned to processors dynamically** (a coordinator owning the assignment, or processors
  claiming ranges through the store) would allow changing the count while running, but needs a hand-over
  protocol per key range — the in-flight items of a range must finish before another processor takes it —
  which is a second leader election inside the first one. The fixed layout reuses the election there is.
- **Bookmarks that survive a count change** (a bookmark per key range, split and merged on a change)
  buy nothing: an automation's bookmark only records what it last produced, for the catch-up guard, and a
  fresh partition needs none.
- **Refusing to start on a conflicting layout** would turn a rolling deploy of a count change into an
  outage of the new instances, and an old lease that has not expired yet into a failed start. A warning
  — an event, the health check, a log line — leaves the decision with an operator, who can tell which
  layout is meant.

## Detecting another layout

The live leases are the only deployment-wide record of which processors run where, so the watch reads
`EventStorage.getLeases()`. A lease is live when its heartbeat plus its ttl reaches the newest heartbeat
the storage reports: expiry is judged on the storage's clock, and the newest heartbeat is the nearest a
reader gets to that clock without an SPI method of its own. A released lease is backdated by the storage,
so a layout stopped through the management stream stops counting at once.

## What it costs

A thread per partition, a lease per partition renewed every heartbeat — all of an instance's leases in
one `requestLeases` call, so the cost in connections does not grow with the count — and a read of the
todo list per partition per round: by default each partition reads the whole list and keeps its own
items. A todo list in a database may select a partition at the source.
