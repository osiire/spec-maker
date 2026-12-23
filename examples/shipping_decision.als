// Shipping: what does an order cost to send, and how fast does it go?

// ---- The values ------------------------------------------------------------

abstract sig Value {}
abstract sig Membership, Total, Destination, Fee, Delivery extends Value {}

// Properties of the input.
one sig Regular, Premium extends Membership {}
one sig Small, Large extends Total {}
one sig Domestic, Overseas extends Destination {}

// What the table decides.
one sig Free, Standard, Surcharge extends Fee {}
one sig Express, Normal extends Delivery {}

one sig Input {
  member: one Membership,
  total: one Total,
  destination: one Destination
}

// ---- The table -------------------------------------------------------------

// A rule applies to the inputs that match `when`; no `when` matches all of them.
abstract sig Rule { when: set Value, then: set Value }
one sig PremiumAtHome   extends Rule {} { when = Premium + Domestic            then = Free + Express }
one sig LargeAtHome     extends Rule {} { when = Large + Domestic              then = Free }
one sig SmallAtHome     extends Rule {} { when = Regular + Small + Domestic    then = Standard }
one sig RegularDelivery extends Rule {} { when = Regular                       then = Normal }
one sig Abroad          extends Rule {} { when = Overseas                      then = Surcharge + Normal }

// Values of one property are alternatives; every property named must match.
pred matches[r: Rule] {
  some r.when & Membership implies Input.member in r.when
  some r.when & Total implies Input.total in r.when
  some r.when & Destination implies Input.destination in r.when
}

one sig Decision { by: set Rule }

fact deciding { Decision.by = { r: Rule | matches[r] } }

// ---- Rules -----------------------------------------------------------------

assert premiumAtHomeGoesExpress {
  (Input.member = Premium and Input.destination = Domestic) implies Express in Decision.by.then
}
check premiumAtHomeGoesExpress

assert largeOrdersShipFree {
  Input.total = Large implies Free in Decision.by.then
}
check largeOrdersShipFree
