# Microservices Architecture Patterns

## Introduction

Microservices architecture decomposes a monolithic application into a collection of loosely coupled, independently deployable services. Each service focuses on a specific business capability and communicates with other services through well-defined APIs.

## Key Patterns

### API Gateway Pattern
An API Gateway serves as a single entry point for all client requests. It handles request routing, composition, and protocol translation. The gateway can also handle cross-cutting concerns like authentication, rate limiting, and monitoring.

Benefits:
- Simplifies client communication
- Reduces the number of round trips
- Provides a unified interface for different backends
- Enables protocol translation (e.g., REST to gRPC)

### Service Discovery
Service Discovery enables services to find each other dynamically without hardcoded addresses. There are two main approaches:

1. **Client-side discovery**: The client queries a service registry and selects an available instance.
2. **Server-side discovery**: The client sends requests to a load balancer, which queries the service registry.

Popular tools: Consul, Eureka, Kubernetes DNS.

### Circuit Breaker Pattern
The Circuit Breaker prevents cascading failures by detecting when a service is failing and short-circuiting requests to it. It has three states:

1. **Closed**: Requests flow normally. Failures are counted.
2. **Open**: Requests fail immediately without calling the service. A timeout timer starts.
3. **Half-Open**: A limited number of test requests are allowed. If they succeed, the circuit closes; if they fail, it opens again.

### CQRS (Command Query Responsibility Segregation)
CQRS separates read and write operations into different models. The write model handles commands that change state, while the read model handles queries. This allows each model to be optimized independently.

Benefits:
- Optimized read and write models
- Better scalability for read-heavy workloads
- Simpler command processing logic
- Independent scaling of reads and writes

### Event Sourcing
Instead of storing the current state, Event Sourcing stores a sequence of state-changing events. The current state is reconstructed by replaying these events. This provides a complete audit trail and enables time-travel debugging.

Key concepts:
- Events are immutable facts that happened in the past
- The event store is the source of truth
- Projections create read-optimized views from events
- Snapshots can optimize replay performance for entities with many events

### Saga Pattern
The Saga pattern manages distributed transactions across multiple services. Instead of using distributed locks, it uses a sequence of local transactions with compensating actions for rollback.

Two approaches:
1. **Choreography**: Each service publishes events that trigger the next step. No central coordinator.
2. **Orchestration**: A central saga orchestrator directs the participant services.

### Database per Service
Each microservice owns its data and has a private database. This ensures loose coupling and allows each service to choose the most appropriate database technology. Services never directly access another service's database.

## Communication Patterns

### Synchronous Communication
- REST APIs (HTTP/JSON)
- gRPC (Protocol Buffers)
- GraphQL

### Asynchronous Communication
- Message queues (RabbitMQ, Amazon SQS)
- Event streaming (Apache Kafka, Amazon Kinesis)
- Pub/Sub messaging

## Deployment Patterns

### Blue-Green Deployment
Maintain two identical production environments. Deploy new versions to the idle environment, then switch traffic. This enables zero-downtime deployments and easy rollback.

### Canary Deployment
Gradually roll out changes to a small subset of users before deploying to the entire infrastructure. Monitor for errors and performance issues before full rollout.

### Containerization
Package each service as a container (Docker) and orchestrate them using Kubernetes. This provides consistent environments, easy scaling, and simplified deployment.
