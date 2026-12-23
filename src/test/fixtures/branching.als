// A flow that only branches, used to test gaps, overlaps and unused arrows.

open util/ordering[Visit]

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

abstract sig Step { writes: set Value }
abstract sig Start, Task, End extends Step {}
one sig Receive extends Start {}
one sig Review extends Task {}
one sig ExpressShipping, StandardShipping extends End {}

fact { no writes }

// An arrow is taken by the inputs that match `when`; no `when` takes all of them.
abstract sig Arrow { from, to: one Step, when: set Value }
one sig Receive_Express  extends Arrow {} { from = Receive  to = ExpressShipping   when = Premium }
one sig Receive_Review   extends Arrow {} { from = Receive  to = Review            when = Regular + High }
one sig Receive_Standard extends Arrow {} { from = Receive  to = StandardShipping  when = Regular + Normal }
one sig Review_Standard  extends Arrow {} { from = Review   to = StandardShipping  no when }

// ---- How an input moves ----------------------------------------------------

// The path: where the input is, its values there, and the arrow it leaves by.
sig Visit { at: lone Step, has: set Value, took: lone Arrow }

// Values of one property are alternatives; every property named must match.
pred takes[a: Arrow, data: set Value] {
  some a.when & Amount implies some data & a.when & Amount
  some a.when & Destination implies some data & a.when & Destination
  some a.when & Membership implies some data & a.when & Membership
}

pred written[s: Step, property, was, now: set Value] {
  some s.writes & property
    implies (one now & property and now & property in s.writes)
    else now & property = was & property
}

// The same step with the same values for the third time: a loop is followed twice.
pred repeated[v: Visit] { #{u: v.prevs | u.at = v.at and u.has = v.has} >= 2 }

fact path {
  first.at = Receive
  first.has = Input.amount + Input.destination + Input.member
  all v: Visit | some v.took iff
    (some v.at and some v.next and not repeated[v] and some a: Arrow | a.from = v.at and takes[a, v.has])
  all v: Visit | some v.took implies {
    v.took.from = v.at
    takes[v.took, v.has]
    v.next.at = v.took.to
    written[v.next.at, Amount, v.has, v.next.has]
    written[v.next.at, Destination, v.has, v.next.has]
    written[v.next.at, Membership, v.has, v.next.has]
  }
  all v: Visit - first | no v.prev.took implies (no v.at and no v.has and no v.took)
}

// ---- Rules -----------------------------------------------------------------

assert highOverseasIsReviewed {
  (Input.amount = High and Input.destination = Overseas) implies Review in Visit.at
}
check highOverseasIsReviewed

assert premiumGoesExpress {
  Input.member = Premium implies ExpressShipping in Visit.at
}
check premiumGoesExpress
