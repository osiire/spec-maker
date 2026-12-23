// Order flow: which path does an input take? Work can be sent back, so an input passes steps in an order.

open util/ordering[Visit]

// ---- Values ----------------------------------------------------------------

abstract sig Value {}
abstract sig Documents, Amount, Verdict extends Value {}
one sig Complete, Incomplete extends Documents {}
one sig Normal, High extends Amount {}
one sig Approved, Rejected extends Verdict {}

one sig Input {
  documents: one Documents,
  amount: one Amount
}

// ---- Steps and arrows ------------------------------------------------------

// A step `writes` a property. With several values, any one of them can come out.
abstract sig Step { writes: set Value }
abstract sig Start, Task, End extends Step {}
one sig Receive extends Start {}
one sig CheckDocuments, Fix, Review extends Task {}
one sig Ship extends End {}

fact writing { writes = Fix -> Complete + Review -> (Approved + Rejected) }

abstract sig Arrow { from, to: one Step, when: set Value }
one sig Receive_Check extends Arrow {} { from = Receive         to = CheckDocuments  no when }
one sig Check_Fix     extends Arrow {} { from = CheckDocuments  to = Fix             when = Incomplete }
one sig Check_Review  extends Arrow {} { from = CheckDocuments  to = Review          when = Complete + High }
one sig Check_Ship    extends Arrow {} { from = CheckDocuments  to = Ship            when = Complete + Normal }
one sig Fix_Check     extends Arrow {} { from = Fix             to = CheckDocuments  no when }
one sig Review_Ship   extends Arrow {} { from = Review          to = Ship            when = Approved }
one sig Review_Fix    extends Arrow {} { from = Review          to = Fix             when = Rejected }

// ---- How an input moves ----------------------------------------------------

// The path: where the input is, its values there, and the arrow it leaves by.
sig Visit { at: lone Step, has: set Value, took: lone Arrow }

// Values of one property are alternatives; every property named must match.
pred takes[a: Arrow, data: set Value] {
  some a.when & Documents implies some data & a.when & Documents
  some a.when & Amount implies some data & a.when & Amount
  some a.when & Verdict implies some data & a.when & Verdict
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
  first.has = Input.documents + Input.amount
  all v: Visit | some v.took iff
    (some v.at and some v.next and not repeated[v] and some a: Arrow | a.from = v.at and takes[a, v.has])
  all v: Visit | some v.took implies {
    v.took.from = v.at
    takes[v.took, v.has]
    v.next.at = v.took.to
    written[v.next.at, Documents, v.has, v.next.has]
    written[v.next.at, Amount, v.has, v.next.has]
    written[v.next.at, Verdict, v.has, v.next.has]
  }
  all v: Visit - first | no v.prev.took implies (no v.at and no v.has and no v.took)
}

// ---- Rules -----------------------------------------------------------------

assert highAmountIsReviewed {
  (Input.amount = High and Ship in Visit.at) implies Review in Visit.at
}
check highAmountIsReviewed

assert atMostTwoFixes { #{v: Visit | v.at = Fix} <= 2 }
check atMostTwoFixes
