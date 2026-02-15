# Event Sourcing Deep Dive

## What is Event Sourcing?

Event Sourcing is a pattern where state changes are captured as a sequence of immutable events rather than storing only the current state. Each event represents a fact that occurred at a specific point in time. The current state of an entity is derived by replaying all events from the beginning.

## Core Principles

### Events are Facts
Events represent things that happened in the past. They are immutable and cannot be changed or deleted. An event might be "OrderPlaced", "ItemAdded", or "PaymentReceived". Events use past tense to indicate they are historical facts.

### Event Store as Source of Truth
The event store is an append-only log that stores all events in order. It serves as the authoritative source of truth for the system. Unlike traditional databases that overwrite state, the event store preserves the complete history.

### State Reconstruction
The current state of an entity is computed by applying all events in sequence, starting from an initial empty state. This is called "replaying" or "folding" events. Each event handler updates the state based on the event data.

```
Initial State -> Event1 -> State1 -> Event2 -> State2 -> ... -> Current State
```

## Benefits

### Complete Audit Trail
Every state change is recorded as an event, providing a complete history of how the system reached its current state. This is invaluable for compliance, debugging, and analytics.

### Temporal Queries
Since all events are preserved, you can reconstruct the state of the system at any point in time. This enables "time travel" debugging and historical analysis.

### Event Replay
Events can be replayed to rebuild projections, fix bugs, or create new views of the data. If a projection has a bug, you can fix the projection logic and replay all events to generate correct data.

### Decoupled Systems
Events naturally support loose coupling. Other services can subscribe to events and react to changes without the originating service knowing about them.

## Implementation Considerations

### Snapshots
For entities with many events, replaying all events can be slow. Snapshots capture the state at a point in time, allowing replay to start from the snapshot instead of the beginning. A common strategy is to create a snapshot every N events (e.g., every 100 events).

### Event Schema Evolution
Events are stored forever, so their schema must evolve carefully. Strategies include:
- **Upcasting**: Transform old events to newer formats during replay
- **Versioning**: Include a version number in events
- **Weak schema**: Use flexible formats that tolerate missing fields

### Eventual Consistency
Projections built from events are eventually consistent. There may be a delay between when an event is written and when projections are updated. Applications must be designed to handle this.

### Event Ordering
Events must be ordered correctly within an entity. Across entities, global ordering is typically not guaranteed. If cross-entity ordering is required, techniques like event timestamps or sequence numbers can help.

## Event Sourcing with Akka

In Akka SDK, Event Sourced Entities provide built-in support for event sourcing:

- Define events as sealed interfaces with record implementations
- Command handlers validate business rules and emit events
- Event handlers are pure functions that update state
- The Akka runtime handles persistence, replay, and snapshotting

Example entity lifecycle:
1. Command arrives at the entity
2. Command handler validates the command against current state
3. If valid, one or more events are persisted
4. Event handlers update the in-memory state
5. Response is sent to the caller

## Common Use Cases

- **Banking**: Transaction ledgers, account balance tracking
- **E-commerce**: Order lifecycle management, inventory tracking
- **Healthcare**: Patient record changes, treatment histories
- **Supply Chain**: Shipment tracking, inventory movements
- **Collaboration**: Document editing history, version control
