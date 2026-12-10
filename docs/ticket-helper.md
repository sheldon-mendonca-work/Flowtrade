3. My recommended ticket-writing standard for FlowTrade
I want us to use three levels of detail.
Ticket type	Detail	Typical structure
Task	Short	Objective + acceptance criteria
Story	Medium	Context + scope + acceptance criteria
Spike	Detailed	Problem + questions + deliverable


---------------------------------------------------------


Example A — Small implementation task
Small
Add health endpoint to Order Service

Description:

Add a health endpoint to Order Service so that its availability can be checked by monitoring systems.

Acceptance criteria:
- Endpoint returns HTTP 200 when healthy.
- Response follows the agreed health response format.
- Automated tests cover the endpoint.
  
  A few paragraphs are enough.
  
  Example B — Bug report
Bug
Duplicate order accepted for the same idempotency key

Description:

Submitting the same order request twice with an identical idempotency key currently creates duplicate orders.

Expected behavior:
- Repeated requests return the original result.
- No duplicate order is persisted.
Evidence:
- Reproduction steps
- Request/response
- Relevant logs
  
  Focused on reproduction and expected behavior.
  
  Example C — Architectural investigation
Spike
Evaluate Matching Engine partition ownership

Description:

Investigate how ownership of instrument order books should be assigned across Matching Engine instances.

Questions:
- How is ownership established?
- What happens when an instance fails?
- How do we prevent two instances from processing the same instrument?
Deliverable:
- Short design document.
- Alternatives and trade-offs.
- Recommended approach.
  
  More detail is justified because the problem is ambiguous.