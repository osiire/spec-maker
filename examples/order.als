// Order lifecycle.
//
// Conventions spec-maker relies on:
//   - `abstract sig State` / `abstract sig Event`, each extended only by `one sig`s
//   - `one sig Machine` with `var state: one State` and `var input: lone Event`
//     (input is the event applied in this step; none means nothing happens)
//   - optional `sig Final in State`: states where it is fine to stay forever

abstract sig State {}
one sig Created, Paid, Shipped, Delivered, Refunding, ManualRefund, Cancelled extends State {}
sig Final in State {}
fact finals { Final = Delivered + Cancelled }

abstract sig Event {}
one sig Pay, Ship, Deliver, Cancel, RefundOk, RefundFail, GiveUp, Settle extends Event {}

abstract sig Money {}
one sig NotCharged, Held, Returned extends Money {}

one sig Machine {
  var state: one State,
  var input: lone Event,
  var money: one Money
}

pred move[e: Event, from: set State, to: State] {
  Machine.input = e and Machine.state in from and Machine.state' = to
}

pred pay     { move[Pay, Created, Paid]        and Machine.money' = Held }
pred ship    { move[Ship, Paid, Shipped]       and Machine.money' = Machine.money }
pred deliver { move[Deliver, Shipped, Delivered] and Machine.money' = Machine.money }
// An unpaid order is cancelled at once. A paid one waits until the money is back,
// because the refund can fail and be tried again.
pred cancel {
  (move[Cancel, Created, Cancelled] or move[Cancel, Paid, Refunding])
  Machine.money' = Machine.money
}
pred refundOk   { move[RefundOk, Refunding, Cancelled]   and Machine.money' = Returned }
pred refundFail { move[RefundFail, Refunding, Refunding] and Machine.money' = Machine.money }
// Stop retrying and leave the refund to a person.
pred giveUp     { move[GiveUp, Refunding, ManualRefund]  and Machine.money' = Machine.money }
// A person has returned the money by hand.
pred settle     { move[Settle, ManualRefund, Cancelled]  and Machine.money' = Returned }
pred idle    { no Machine.input and Machine.state' = Machine.state and Machine.money' = Machine.money }

fact init { Machine.state = Created and Machine.money = NotCharged }
fact behavior { always (pay or ship or deliver or cancel or refundOk or refundFail or giveUp or settle or idle) }

// Scenarios to look at.
run paidThenCancelled {
  eventually (Machine.input = Pay and eventually Machine.input = Cancel)
} for 10 steps

// Rules that must always hold.
assert cancelledOrderHoldsNoMoney {
  always (Machine.state = Cancelled implies Machine.money != Held)
}
check cancelledOrderHoldsNoMoney for 10 steps
