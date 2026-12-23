// Sketch: who may do what to an order.
// Plain Alloy: spec-maker shows its rules and counterexamples as objects.

abstract sig Role {}
one sig Support, Warehouse, Finance extends Role {}

// Anyone can be a customer; staff also hold roles.
sig User { roles: set Role }

abstract sig State {}
one sig Created, Paid, Shipped, Delivered, Cancelled extends State {}

sig Order { owner: one User, state: one State }

abstract sig Action {}
one sig View, Pay, Cancel, Ship, Refund extends Action {}

// The whole policy. Anything not listed here is denied.
pred allowed[u: User, a: Action, o: Order] {
     (a = View   and (u = o.owner or some u.roles))
  or (a = Pay    and u = o.owner and o.state = Created)
  or (a = Cancel and (u = o.owner or Support in u.roles) and o.state in Created + Paid)
  or (a = Ship   and Warehouse in u.roles and o.state = Paid)
  or (a = Refund and Finance in u.roles and u != o.owner and o.state = Cancelled)
}

// Rules the policy should satisfy.
assert strangersCanDoNothing {
  all u: User, o: Order, a: Action | (u != o.owner and no u.roles) implies not allowed[u, a, o]
}
assert nobodyRefundsTheirOwnOrder {
  all o: Order | not allowed[o.owner, Refund, o]
}
check strangersCanDoNothing for 4
check nobodyRefundsTheirOwnOrder for 4

// Make sure the rules above are not satisfied just because no refund is possible.
run someoneCanRefund { some u: User, o: Order | allowed[u, Refund, o] } for 4
