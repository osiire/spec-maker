// Order fulfilment flow.

// ---- The steps -------------------------------------------------------------

abstract sig Step {}
abstract sig Task, Choice, Fork, Join, End extends Step {}
one sig Start extends Step {}

one sig Receive, Pay, Cancel, Pick, Backorder, Pack, Invoice, Ship extends Task {}
one sig PaymentOk, InStock extends Choice {}   // takes one of its arrows
one sig Split extends Fork {}                  // takes all of its arrows
one sig Ready extends Join {}                  // waits for all arrows into it
one sig Completed, Cancelled extends End {}

// ---- The arrows ------------------------------------------------------------

abstract sig Arrow { from, to: one Step }
one sig Start_Receive        extends Arrow {} { from = Start      to = Receive }
one sig Receive_Pay          extends Arrow {} { from = Receive    to = Pay }
one sig Pay_PaymentOk        extends Arrow {} { from = Pay        to = PaymentOk }
one sig PaymentOk_Split      extends Arrow {} { from = PaymentOk  to = Split }
one sig PaymentOk_Cancel     extends Arrow {} { from = PaymentOk  to = Cancel }
one sig Cancel_Cancelled     extends Arrow {} { from = Cancel     to = Cancelled }
one sig Split_Pick           extends Arrow {} { from = Split      to = Pick }
one sig Split_Invoice        extends Arrow {} { from = Split      to = Invoice }
one sig Pick_InStock         extends Arrow {} { from = Pick       to = InStock }
one sig InStock_Pack         extends Arrow {} { from = InStock    to = Pack }
one sig InStock_Backorder    extends Arrow {} { from = InStock    to = Backorder }
one sig Backorder_Cancel     extends Arrow {} { from = Backorder  to = Cancel }
one sig Pack_Ready           extends Arrow {} { from = Pack       to = Ready }
one sig Invoice_Ready        extends Arrow {} { from = Invoice    to = Ready }
one sig Ready_Ship           extends Arrow {} { from = Ready      to = Ship }
one sig Ship_Completed       extends Arrow {} { from = Ship       to = Completed }

// ---- How work moves --------------------------------------------------------

// Running `s` turns the tokens `now` into `later`.
// A token on an arrow means the step before has finished and the step after has not started.
pred moves[s: Step, now, later: set Arrow] {
  s in Join implies (to.s in now and later = now - to.s + from.s)
  else s in Choice implies
    (some i: now & to.s, o: from.s | later = now - i + o)
  else
    (s not in Start + End and some i: now & to.s | later = now - i + from.s)
}

one sig Process { var token: set Arrow, var ran: lone Step }

fact behavior {
  Process.token = from.Start
  always (some Process.ran
    implies moves[Process.ran, Process.token, Process.token']
    else Process.token' = Process.token)
}

// ---- Scenarios and rules ---------------------------------------------------

run shipped { eventually Process.ran = Ship } for 14 steps

assert shipsOnlyAfterInvoice {
  always (Process.ran = Ship implies once Process.ran = Invoice)
}
check shipsOnlyAfterInvoice for 14 steps
