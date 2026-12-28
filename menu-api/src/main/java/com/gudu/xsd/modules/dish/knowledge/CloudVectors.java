package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeBudget.*;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/** 文档、检索、评测共用唯一发送边界。不让厂商异常、提示或凭据离开适配层。 */
@Component
class CloudVectors {
    static class Failure extends RuntimeException {
        Failure(String code) {
            super(code, null, false, false);
        }
    }

    static final class Usage {
        private final long ceiling;
        private long charged;
        int attempts, tokens, retries;
        final Long syncId;
        final String batchId;
        final long revision;
        final long consentVersion;

        Usage(long ceiling) {
            this(ceiling, null);
        }

        Usage(long ceiling, Long syncId) {
            this(ceiling, syncId, null, 0, 0);
        }

        Usage(long ceiling, Long syncId, String batchId, long revision, long consentVersion) {
            this.batchId = batchId;
            this.revision = revision;
            this.consentVersion = consentVersion;
            this.ceiling = ceiling;
            this.syncId = syncId;
        }

        long cost() {
            return charged;
        }

        void check(long hold) {
            if (hold <= 0 || ceiling - charged < hold) throw new Failure("BUDGET");
        }
    }

    private final RecipeBudget budget;
    private final RecipeOptions options;
    private final BailianClient client;

    CloudVectors(RecipeBudget budget, RecipeOptions options, BailianClient client) {
        this.budget = budget;
        this.options = options;
        this.client = client;
    }

    float[] embed(String text, Permit permit, BooleanSupplier eligible, Usage usage) {
        if (text == null || text.isBlank() || Recipe.bytes(text) > Recipe.MAX_BYTES)
            throw new Failure("INPUT");
        try {
            long epoch = budget.shutdownEpoch();
            if (!eligible.getAsBoolean() || !budget.authorized(permit, usage))
                throw new Failure("PAUSED");
            var request = client.request(text, options.key);
            while (true) {
                long hold = options.rate * MAX_INPUT;
                if (!budget.sameEpoch(epoch)) throw new Failure("PAUSED");
                usage.check(hold);
                var ticket = budget.reserve(permit, usage, text);
                if (ticket == null) throw new Failure("PAUSED");
                boolean sent = false;
                try {
                    if (!eligible.getAsBoolean() || !budget.authorized(permit, usage)
                            || !budget.canSend(ticket) || !budget.sameEpoch(epoch))
                        throw new Failure("PAUSED");
                    sent = true;
                    usage.attempts++;
                    usage.charged += hold;
                    var reply = client.send(request);
                    if (reply.status() == 429
                            || reply.status() == 401
                            || reply.status() == 403
                            || reply.status() == 400) {
                        budget.settle(ticket, 0);
                        usage.charged -= hold;
                        if (reply.status() == 429 && usage.retries == 0) {
                            usage.retries++;
                            Thread.sleep(150);
                            continue;
                        }
                        throw new Failure(reply.status() == 429 ? "RATE_LIMIT" : "REJECTED");
                    }
                    if (reply.status() != 200 || reply.input() <= 0) throw new Failure("UNKNOWN");
                    budget.settle(ticket, reply.input());
                    usage.tokens += reply.input();
                    usage.charged += reply.input() * ticket.rate() - hold;
                    if (reply.input() > MAX_INPUT || reply.vector() == null)
                        throw new Failure("RESPONSE");
                    if (!eligible.getAsBoolean() || !budget.authorized(permit, usage)
                            || !budget.sameEpoch(epoch))
                        throw new Failure("PAUSED");
                    return reply.vector();
                } finally {
                    if (!sent) budget.releaseUnsent(ticket);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure("UNKNOWN");
        } catch (IOException e) {
            throw new Failure("UNKNOWN");
        } catch (Failure e) {
            throw e;
        } catch (RuntimeException e) {
            throw new Failure("UNAVAILABLE");
        }
    }
}
