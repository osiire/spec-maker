// Order routing: which path handles an input with these properties?

// ---- The input and its properties ------------------------------------------

abstract sig Value {}
abstract sig Amount, Destination, Membership extends Value {}
one sig Normal, High extends Amount {}
one sig Domestic, Overseas extends Destination {}
one sig Regular, Premium extends Membership {}

one sig Input {
  amount: one Amount,
  destination: one Destination,
  member: one Membership
}

// ---- The steps and arrows --------------------------------------------------

abstract sig Step {}
abstract sig Start, Task, End extends Step {}
one sig Receive extends Start {}
one sig Review extends Task {}
one sig ExpressShipping, StandardShipping extends End {}

// An arrow is taken by the inputs that match `when`; no `when` takes all of them.
abstract sig Arrow { from, to: one Step, when: set Value }
one sig Receive_Express  extends Arrow {} { from = Receive  to = ExpressShipping   when = Premium }
one sig Receive_Review   extends Arrow {} { from = Receive  to = Review            when = Regular + High }
one sig Receive_Standard extends Arrow {} { from = Receive  to = StandardShipping  when = Regular + Normal }
one sig Review_Standard  extends Arrow {} { from = Review   to = StandardShipping  no when }

// ---- How an input is routed ------------------------------------------------

// Values of one property are alternatives; every property named must match.
pred takes[a: Arrow] {
  some a.when & Amount implies Input.amount in a.when
  some a.when & Destination implies Input.destination in a.when
  some a.when & Membership implies Input.member in a.when
}

one sig Route { used: set Arrow }

fact routing {
  let next = { x, y: Step | some a: Arrow | a.from = x and a.to = y and takes[a] } |
    Route.used = { a: Arrow | takes[a] and a.from in Receive.*next }
}

// ---- Rules -----------------------------------------------------------------

assert highOverseasIsReviewed {
  (Input.amount = High and Input.destination = Overseas) implies Review in Route.used.to
}
check highOverseasIsReviewed

assert premiumGoesExpress {
  Input.member = Premium implies ExpressShipping in Route.used.to
}
check premiumGoesExpress
