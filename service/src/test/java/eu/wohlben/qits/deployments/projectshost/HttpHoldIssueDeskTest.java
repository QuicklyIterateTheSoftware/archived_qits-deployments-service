package eu.wohlben.qits.deployments.projectshost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import eu.wohlben.qits.deployments.deployments.control.HoldIssueDesk;
import eu.wohlben.qits.pact.consumer.GoldenMasters;
import org.junit.jupiter.api.Test;

/**
 * {@link HttpHoldIssueDesk#workItemOf}: the work item a held release request is for, read off one
 * of its source branches (qits-3875). The read itself is {@code Contracts.RELEASE}'s, whose mock
 * answers every source as the first recorded one; the recorded answer whole is read here.
 */
class HttpHoldIssueDeskTest {

  @Test
  void theRecordedHeldRequestIsHeldForItsTicketBranch() {
    HoldIssueDesk.Held held =
        HttpHoldIssueDesk.heldOf(
            GoldenMasters.of("qits-release-service", "qits-release")
                .json("a released request whose deploy is held for a ticket", "getReleaseRequest")
                .path("request"));
    assertEquals("a-person", held.holder());
    assertEquals("qits-12", held.workItem());
    assertEquals("Hold it until qits-12 is verified on dev.", held.reason());
  }

  @Test
  void aTicketBranchNamesItsTicket() {
    assertEquals("qits-12", HttpHoldIssueDesk.workItemOf("ticket/qits-12"));
  }

  @Test
  void anEpicBranchNamesItsEpic() {
    assertEquals("qits-40", HttpHoldIssueDesk.workItemOf("epic/qits-40"));
  }

  @Test
  void anyOtherBranchNamesNoWorkItem() {
    assertNull(HttpHoldIssueDesk.workItemOf("main"));
    assertNull(HttpHoldIssueDesk.workItemOf("maintenance/bump-qits-integrations"));
    assertNull(HttpHoldIssueDesk.workItemOf("feature/ticket/qits-12"));
  }

  @Test
  void aPrefixWithNoIdOrADeeperPathNamesNoWorkItem() {
    assertNull(HttpHoldIssueDesk.workItemOf("ticket/"));
    assertNull(HttpHoldIssueDesk.workItemOf("ticket/qits-12/wip"));
    assertNull(HttpHoldIssueDesk.workItemOf(null));
  }
}
