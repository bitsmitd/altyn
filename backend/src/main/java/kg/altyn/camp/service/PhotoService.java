package kg.altyn.camp.service;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.Base64ImageSource;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StructuredMessageCreateParams;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import kg.altyn.camp.domain.Entities.Ticket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Разбор фото поломки онлайн-моделью (необязателен). Включается ключом AI_API_KEY.
 * Модель только подсказывает коменданту: что на фото, какой это вид поломки и срочно ли. Решение остаётся за человеком.
 * Без ключа или без интернета заявка просто остаётся с фото.
 */
@Service
public class PhotoService {
    private static final Logger log = LoggerFactory.getLogger(PhotoService.class);

    public record Verdict(
            @JsonPropertyDescription("Вид поломки, одно из: PLUMBING (сантехника, вода), ELECTRIC (электрика), HEATING (отопление), TECH (бытовая техника), FURNITURE (мебель, двери, окна), OTHER (другое или на фото не видно поломки)")
            String category,
            @JsonPropertyDescription("true, если на фото видна опасность для людей или имущества: вода на полу, искрение, следы горения, оголённые провода")
            boolean urgent,
            @JsonPropertyDescription("Одно короткое предложение по-русски для коменданта: что видно на фото. Без догадок о том, чего не видно")
            String summary,
            @JsonPropertyDescription("Одно короткое предложение по-русски: что сделать в первую очередь до прихода мастера (например, перекрыть воду, обесточить комнату). Пусто, если на фото не видно поломки")
            String advice) { }

    final StateService state;
    @Value("${app.ai.api-key:}") String key;
    @Value("${app.ai.model:}") String model;
    @Value("${app.gemini.api-key:}") String geminiKey;
    @Value("${app.gemini.model:}") String geminiModel;
    private final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
    private final java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();
    private AnthropicClient client;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "photo-ai"); t.setDaemon(true); return t; });

    public PhotoService(StateService state) { this.state = state; }

    static final String SYSTEM = "Ты помогаешь коменданту вахтового общежития. Жилец прислал фото поломки в комнате. "
            + "Опиши только то, что действительно видно на фото. Если поломку не разобрать, выбери OTHER и так и напиши.";

    private boolean gemini() { return geminiKey != null && !geminiKey.isBlank(); }
    public boolean on() { return gemini() || (key != null && !key.isBlank()); }

    /** Запрос к Gemini: фото и просьба вернуть ответ строго по схеме. */
    private Verdict askGemini(String mime, String data) throws Exception {
        var root = json.createObjectNode();
        root.putObject("systemInstruction").putArray("parts").addObject().put("text", SYSTEM);
        var parts = root.putArray("contents").addObject().put("role", "user").putArray("parts");
        var img = parts.addObject().putObject("inlineData"); img.put("mimeType", mime); img.put("data", data);
        parts.addObject().put("text", "Что сломано на этом фото?");
        var cfg = root.putObject("generationConfig");
        cfg.put("responseMimeType", "application/json");
        var schema = cfg.putObject("responseSchema"); schema.put("type", "OBJECT");
        var props = schema.putObject("properties");
        var cat = props.putObject("category"); cat.put("type", "STRING");
        cat.put("description", "Вид поломки: PLUMBING сантехника и вода, ELECTRIC электрика, HEATING отопление, TECH бытовая техника, FURNITURE мебель, двери, окна, OTHER другое или поломки не видно");
        var en = cat.putArray("enum"); for (String c : ExtraService.CATEGORY.keySet()) en.add(c);
        props.putObject("urgent").put("type", "BOOLEAN").put("description", "true, если видна опасность: вода на полу, искрение, следы горения, оголённые провода");
        props.putObject("summary").put("type", "STRING").put("description", "Одно короткое предложение по-русски: что видно на фото, без догадок");
        props.putObject("advice").put("type", "STRING").put("description", "Одно короткое предложение по-русски: что сделать в первую очередь до прихода мастера. Пустая строка, если поломки не видно");
        var req = schema.putArray("required"); req.add("category"); req.add("urgent"); req.add("summary"); req.add("advice");
        String m = geminiModel == null || geminiModel.isBlank() ? "gemini-flash-latest" : geminiModel.trim();
        var rq = java.net.http.HttpRequest.newBuilder(java.net.URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + m + ":generateContent"))
                .timeout(java.time.Duration.ofSeconds(60)).header("Content-Type", "application/json").header("x-goog-api-key", geminiKey.trim())
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json.writeValueAsString(root), java.nio.charset.StandardCharsets.UTF_8)).build();
        var rs = http.send(rq, java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
        if (rs.statusCode() != 200) throw new IllegalStateException("Gemini ответил " + rs.statusCode() + ": " + rs.body().substring(0, Math.min(300, rs.body().length())));
        String text = json.readTree(rs.body()).path("candidates").path(0).path("content").path("parts").path(0).path("text").asText(null);
        if (text == null) return null;
        var v = json.readTree(text);
        return new Verdict(v.path("category").asText("OTHER"), v.path("urgent").asBoolean(false), v.path("summary").asText(null), v.path("advice").asText(null));
    }

    private synchronized AnthropicClient client() {
        if (client == null) client = AnthropicOkHttpClient.builder().apiKey(key.trim()).build();
        return client;
    }

    public void analyze(Long id) {
        if (!on()) return;
        worker.submit(() -> {
            try {
                Ticket t = state.tickets.findById(id).orElse(null);
                if (t == null || t.photo == null) return;
                int comma = t.photo.indexOf(',');
                String head = t.photo.substring(0, comma);
                Base64ImageSource.MediaType type = head.contains("png") ? Base64ImageSource.MediaType.IMAGE_PNG
                        : head.contains("webp") ? Base64ImageSource.MediaType.IMAGE_WEBP : Base64ImageSource.MediaType.IMAGE_JPEG;
                String mime = head.contains("png") ? "image/png" : head.contains("webp") ? "image/webp" : "image/jpeg";
                Verdict v;
                if (gemini()) v = askGemini(mime, t.photo.substring(comma + 1));
                else {
                StructuredMessageCreateParams<Verdict> params = MessageCreateParams.builder()
                        .model(model == null || model.isBlank() ? "claude-opus-5-5" : model.trim())
                        .maxTokens(2000L)
                        .outputConfig(Verdict.class)
                        .system(SYSTEM)
                        .addUserMessageOfContentBlockParams(List.of(
                                ContentBlockParam.ofImage(Base64ImageSource.builder().mediaType(type).data(t.photo.substring(comma + 1)).build()),
                                ContentBlockParam.ofText("Что сломано на этом фото?")))
                        .build();
                v = client().messages().create(params).content().stream()
                        .flatMap(b -> b.text().stream()).map(x -> x.text()).findFirst().orElse(null);
                }
                Ticket fresh = state.tickets.findById(id).orElse(null);
                if (fresh == null || !Objects.equals(fresh.photo, t.photo)) return;
                if (v == null || v.summary() == null) { fresh.photoState = "FAILED"; state.tickets.save(fresh); return; }
                fresh.photoCategory = ExtraService.CATEGORY.containsKey(v.category()) ? v.category() : "OTHER";
                fresh.photoUrgent = v.urgent();
                fresh.photoNote = v.summary().length() > 400 ? v.summary().substring(0, 400) : v.summary();
                String adv = v.advice() == null || v.advice().isBlank() || "OTHER".equals(fresh.photoCategory) ? null : v.advice().trim();
                fresh.photoAdvice = adv == null ? null : adv.length() > 380 ? adv.substring(0, 380) : adv;
                fresh.photoState = "DONE";
                state.tickets.save(fresh);
            } catch (Exception e) {
                log.info("Разбор фото не выполнен: {}", e.toString());
                try { Ticket t = state.tickets.findById(id).orElse(null); if (t != null) { t.photoState = "OFF"; state.tickets.save(t); } } catch (Exception ignored) { }
            }
        });
    }
}
