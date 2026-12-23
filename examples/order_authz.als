// Who may do what to an order, depending on its state.

// ---- The values ------------------------------------------------------------

abstract sig Value {}
abstract sig Relation, Role, Action, State extends Value {}
one sig Owner, Other extends Relation {}           // is it the user's own order?
one sig Support, Warehouse, Finance extends Role {}
one sig View, Pay, Cancel, Ship, Refund extends Action {}
one sig Created, Paid, Shipped, Delivered, Cancelled extends State {}

// ---- A request -------------------------------------------------------------

one sig Request {
  relation: one Relation,
  roles: set Role,          // staff may hold several; customers have none
  action: one Action,
  state: one State
}

// ---- The policy ------------------------------------------------------------

// A grant allows the requests that match `when`. Anything no grant matches is denied.
abstract sig Grant { when: set Value }
one sig OwnerViews     extends Grant {} { when = Owner + View }
one sig StaffViews     extends Grant {} { when = Support + Warehouse + Finance + View }
one sig OwnerPays      extends Grant {} { when = Owner + Pay + Created }
one sig OwnerCancels   extends Grant {} { when = Owner + Cancel + Created + Paid }
one sig SupportCancels extends Grant {} { when = Support + Cancel + Created + Paid }
one sig WarehouseShips extends Grant {} { when = Warehouse + Ship + Paid }
one sig FinanceRefunds extends Grant {} { when = Finance + Other + Refund + Cancelled }

// Values of one property are alternatives; every property named must match.
// Holding any one of the named roles is enough.
pred matches[g: Grant] {
  some g.when & Relation implies Request.relation in g.when
  some g.when & Role implies some Request.roles & g.when
  some g.when & Action implies Request.action in g.when
  some g.when & State implies Request.state in g.when
}

one sig Decision { by: set Grant }

fact deciding { Decision.by = { g: Grant | matches[g] } }

// ---- Rules -----------------------------------------------------------------

assert strangersCanDoNothing {
  (Request.relation = Other and no Request.roles) implies no Decision.by
}
check strangersCanDoNothing

assert nobodyRefundsTheirOwnOrder {
  (Request.relation = Owner and Request.action = Refund) implies no Decision.by
}
check nobodyRefundsTheirOwnOrder

// Whoever can refund must not also be able to cancel other people's orders.
assert refundersCannotCancelForSoD {
  (Finance in Request.roles and Request.relation = Other and Request.action = Cancel)
    implies no Decision.by
}
check refundersCannotCancelForSoD
