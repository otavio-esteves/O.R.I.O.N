import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import network.orion.core.orchestrator.chat.*;
import network.orion.core.orchestrator.routing.*;
import network.orion.core.model.OrionMemoryOrigin;

/** Produce only synthetic fixtures. The app has no connection to the benchmark server. */
class DialogueProbe {
    static OrionChatModel model = new OrionChatModel("fixture", "test", 1024, 96, 2,
        prompt -> prompt.getBytes(StandardCharsets.UTF_8).length + 3, OrionChatPromptStyle.PLAIN_TEXT);

    public static void main(String[] args) throws Exception {
        OrionIntentRouter router = new OrionIntentRouter();
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            String[] fields = line.split("\t");
            for (OrionRoutingSource source : List.of(OrionRoutingSource.UI_TEXT, OrionRoutingSource.VOICE_FINAL)) {
                OrionRoutingInput input = new OrionRoutingInput(fields[2], UUID.randomUUID(), UUID.randomUUID(), source, true);
                if (!(router.route(input) instanceof OrionIntentRoute.CognitiveCandidate)) {
                    throw new IllegalStateException("Fixture does not enter cognitive routing for " + source);
                }
            }
            List<OrionChatTurn> history = new ArrayList<>();
            if (!fields[1].equals("-")) {
                for (String text : fields[1].split("[|]")) {
                    boolean user = history.size() % 2 == 0;
                    String exact = user ? null : OrionConversation.INSTANCE.localAnswer(
                        history.get(history.size()-1).getText(), history.subList(0,history.size()-1));
                    OrionMemoryOrigin source = user ? OrionMemoryOrigin.USER_DECLARED :
                        text.equals(exact) ? OrionMemoryOrigin.SYSTEM_DERIVED : OrionMemoryOrigin.LLM_INFERRED;
                    history.add(new OrionChatTurn(UUID.randomUUID(), user, text, null, source, null, false, null));
                }
            }
            String answer = OrionConversation.INSTANCE.localAnswer(fields[2], history);
            if (answer == null) answer = OrionConversation.INSTANCE.missingReference(fields[2], history);
            String content = answer != null ? answer : "\n" + Objects.requireNonNull(
                OrionChatContext.INSTANCE.build(fields[2], history, model, List.of())).getPrompt();
            System.out.println((answer == null ? "model" : "local") + "\t" +
                Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8)));
        }
    }
}
