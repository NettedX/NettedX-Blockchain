import io.github.cdimascio.dotenv.Dotenv;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Bool;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;

import org.web3j.crypto.Credentials;

import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.core.methods.response.TransactionReceipt;

import org.web3j.protocol.websocket.WebSocketService;

import org.web3j.tx.RawTransactionManager;
import org.web3j.tx.TransactionManager;

import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;


public class Keeper {

    // ============================================================
    // Configuration
    // ============================================================

    private static String WS_RPC_URL;
    private static String NETTING_ADDRESS;
    private static String PRIVATE_KEY;

    private static long RECONNECT_DELAY_SECONDS;
    private static long RECEIPT_TIMEOUT_SECONDS;
    private static int MAX_CATCH_UP_ACTIONS;


    // ============================================================
    // Web3
    // ============================================================

    private static Web3j web3j;

    private static WebSocketService webSocketService;

    private static Credentials credentials;

    private static TransactionManager transactionManager;


    // ============================================================
    // Main
    // ============================================================

    public static void main(String[] args) {

        try {

            loadConfiguration();

        } catch (Exception e) {

            System.err.println(
                    "Configuration error: "
                            + e.getMessage()
            );

            System.exit(2);
            return;
        }


        while (true) {

            try {

                runKeeper();

            } catch (Exception e) {

                System.err.println();
                System.err.println(
                        "========================================"
                );

                System.err.println(
                        "Keeper connection failed."
                );

                System.err.println(
                        "Reason: "
                                + e.getMessage()
                );

                System.err.println(
                        "Reconnecting in "
                                + RECONNECT_DELAY_SECONDS
                                + " seconds..."
                );

                System.err.println(
                        "========================================"
                );

                closeConnection();

                try {

                    Thread.sleep(
                            RECONNECT_DELAY_SECONDS * 1000
                    );

                } catch (InterruptedException interruptedException) {

                    Thread.currentThread().interrupt();

                    System.out.println(
                            "Keeper stopped."
                    );

                    return;
                }
            }
        }
    }


    // ============================================================
    // Load .env
    // ============================================================

    private static void loadConfiguration() {

        Dotenv dotenv = Dotenv.configure()
                .ignoreIfMissing()
                .load();


        WS_RPC_URL = getEnv(
                dotenv,
                "WS_RPC_URL",
                "ws://127.0.0.1:8545"
        );

        NETTING_ADDRESS = getEnv(
                dotenv,
                "NETTING_ADDRESS",
                ""
        );

        PRIVATE_KEY = getEnv(
                dotenv,
                "PRIVATE_KEY",
                ""
        );


        RECONNECT_DELAY_SECONDS =
                getPositiveLong(
                        getEnv(
                                dotenv,
                                "RECONNECT_DELAY_SECONDS",
                                "3"
                        ),
                        "RECONNECT_DELAY_SECONDS"
                );


        RECEIPT_TIMEOUT_SECONDS =
                getPositiveLong(
                        getEnv(
                                dotenv,
                                "RECEIPT_TIMEOUT_SECONDS",
                                "30"
                        ),
                        "RECEIPT_TIMEOUT_SECONDS"
                );


        MAX_CATCH_UP_ACTIONS =
                (int) getPositiveLong(
                        getEnv(
                                dotenv,
                                "MAX_CATCH_UP_ACTIONS",
                                "20"
                        ),
                        "MAX_CATCH_UP_ACTIONS"
                );


        if (!WS_RPC_URL.startsWith("ws://")
                && !WS_RPC_URL.startsWith("wss://")) {

            throw new IllegalArgumentException(
                    "WS_RPC_URL must start with ws:// or wss://"
            );
        }


        if (!isAddress(NETTING_ADDRESS)) {

            throw new IllegalArgumentException(
                    "NETTING_ADDRESS is missing or invalid"
            );
        }


        if (PRIVATE_KEY.isBlank()) {

            throw new IllegalArgumentException(
                    "PRIVATE_KEY is missing"
            );
        }


        try {

            credentials = Credentials.create(
                    PRIVATE_KEY.replaceFirst("^0x", "")
            );

        } catch (Exception e) {

            throw new IllegalArgumentException(
                    "PRIVATE_KEY is invalid",
                    e
            );
        }


        System.out.println(
                "Configuration loaded."
        );

        System.out.println(
                "RPC: "
                        + WS_RPC_URL
        );

        System.out.println(
                "Netting: "
                        + NETTING_ADDRESS
        );

        System.out.println(
                "Keeper: "
                        + credentials.getAddress()
        );
    }


    private static String getEnv(
            Dotenv dotenv,
            String name,
            String defaultValue
    ) {

        String systemValue =
                System.getenv(name);

        if (systemValue != null
                && !systemValue.isBlank()) {

            return systemValue.trim();
        }


        String dotenvValue =
                dotenv.get(name);

        if (dotenvValue != null
                && !dotenvValue.isBlank()) {

            return dotenvValue.trim();
        }


        return defaultValue;
    }


    private static long getPositiveLong(
            String value,
            String name
    ) {

        try {

            long number =
                    Long.parseLong(value);

            if (number <= 0) {

                throw new IllegalArgumentException(
                        name
                                + " must be greater than zero"
                );
            }

            return number;

        } catch (NumberFormatException e) {

            throw new IllegalArgumentException(
                    name
                            + " must be an integer",
                    e
            );
        }
    }


    private static boolean isAddress(
            String address
    ) {

        return address != null
                && address.matches(
                "^0x[0-9a-fA-F]{40}$"
        );
    }


    // ============================================================
    // Start Keeper
    // ============================================================

    private static void runKeeper()
            throws Exception {

        System.out.println();
        System.out.println(
                "========================================"
        );
        System.out.println(
                "          NettedX Java Keeper"
        );
        System.out.println(
                "========================================"
        );


        // --------------------------------------------------------
        // Connect WebSocket
        // --------------------------------------------------------

        webSocketService =
                new WebSocketService(
                        WS_RPC_URL,
                        false
                );

        webSocketService.connect();


        web3j =
                Web3j.build(
                        webSocketService
                );


        // --------------------------------------------------------
        // Check connection
        // --------------------------------------------------------

        String clientVersion =
                web3j
                        .web3ClientVersion()
                        .send()
                        .getWeb3ClientVersion();


        BigInteger chainId =
                web3j
                        .ethChainId()
                        .send()
                        .getChainId();


        BigInteger latestBlock =
                web3j
                        .ethBlockNumber()
                        .send()
                        .getBlockNumber();


        System.out.println(
                "Connected."
        );

        System.out.println(
                "Client: "
                        + clientVersion
        );

        System.out.println(
                "Chain ID: "
                        + chainId
        );

        System.out.println(
                "Latest block: "
                        + latestBlock
        );


        // --------------------------------------------------------
        // Create transaction manager
        // --------------------------------------------------------

        transactionManager =
                new RawTransactionManager(
                        web3j,
                        credentials
                );


        // --------------------------------------------------------
        // Check owner
        // --------------------------------------------------------

        verifyOwner();


        // --------------------------------------------------------
        // Initial catch-up
        // --------------------------------------------------------

        System.out.println();

        System.out.println(
                "Checking pending automation..."
        );

        processDueActions();


        // --------------------------------------------------------
        // Subscribe to new blocks
        // --------------------------------------------------------

        System.out.println();

        System.out.println(
                "Listening for new blocks..."
        );


        web3j
                .blockFlowable(false)
                .subscribe(

                        block -> {

                            try {

                                BigInteger blockNumber =
                                        block
                                                .getBlock()
                                                .getNumber();


                                System.out.println();

                                System.out.println(
                                        "New block: "
                                                + blockNumber
                                );


                                processDueActions();

                            } catch (Exception e) {

                                System.err.println(
                                        "Action failed: "
                                                + e.getMessage()
                                );

                                e.printStackTrace();
                            }
                        },


                        error -> {

                            throw new RuntimeException(
                                    "WebSocket subscription failed",
                                    error
                            );
                        }
                );


        // --------------------------------------------------------
        // Keep application alive
        // --------------------------------------------------------

        CountDownLatch latch =
                new CountDownLatch(1);

        latch.await();
    }


    // ============================================================
    // Owner Check
    // ============================================================

    private static void verifyOwner()
            throws Exception {

        String owner =
                callOwner();


        String keeperAddress =
                credentials.getAddress();


        System.out.println();

        System.out.println(
                "Keeper address: "
                        + keeperAddress
        );

        System.out.println(
                "Netting owner:  "
                        + owner
        );


        if (!keeperAddress.equalsIgnoreCase(owner)) {

            throw new IllegalStateException(
                    "Configured PRIVATE_KEY does not belong "
                            + "to the Netting owner."
            );
        }


        System.out.println(
                "Owner check: OK"
        );
    }


    // ============================================================
    // Process automation
    // ============================================================

    private static void processDueActions()
            throws Exception {


        for (
                int i = 0;
                i < MAX_CATCH_UP_ACTIONS;
                i++
        ) {


            AutomationState state =
                    callAutomationState();


            System.out.println(
                    "Automation state:"
                            + " freezeNeeded="
                            + state.freezeNeeded
                            + ", settlementNeeded="
                            + state.settlementNeeded
            );


            // ----------------------------------------------------
            // Freeze
            // ----------------------------------------------------

            if (state.freezeNeeded) {

                System.out.println(
                        "Freeze is required."
                );


                TransactionReceipt receipt =
                        sendFreezeWindow();


                System.out.println(
                        "freezeWindow confirmed."
                );


                System.out.println(
                        "Transaction: "
                                + receipt.getTransactionHash()
                );


                System.out.println(
                        "Block: "
                                + receipt.getBlockNumber()
                );


                // Re-check state immediately.
                continue;
            }


            // ----------------------------------------------------
            // Settlement
            // ----------------------------------------------------

            if (state.settlementNeeded) {

                System.out.println(
                        "Settlement is required."
                );


                TransactionReceipt receipt =
                        sendExecuteWindow();


                System.out.println(
                        "executeWindow confirmed."
                );


                System.out.println(
                        "Transaction: "
                                + receipt.getTransactionHash()
                );


                System.out.println(
                        "Block: "
                                + receipt.getBlockNumber()
                );


                // Re-check state immediately.
                continue;
            }


            // ----------------------------------------------------
            // Nothing to do
            // ----------------------------------------------------

            return;
        }


        System.out.println(
                "WARNING: MAX_CATCH_UP_ACTIONS reached."
        );
    }


    // ============================================================
    // owner()
    // ============================================================

    private static String callOwner()
            throws Exception {


        Function function =
                new Function(
                        "owner",
                        Collections.emptyList(),
                        Collections.singletonList(
                                new TypeReference<Address>() {}
                        )
                );


        List<Type> result =
                ethCall(function);


        return (String)
                result
                        .get(0)
                        .getValue();
    }


    // ============================================================
    // automationState()
    // ============================================================

    private static AutomationState
    callAutomationState()
            throws Exception {


        Function function =
                new Function(
                        "automationState",
                        Collections.emptyList(),
                        Arrays.asList(

                                new TypeReference<Bool>() {},

                                new TypeReference<Bool>() {}
                        )
                );


        List<Type> result =
                ethCall(function);


        boolean freezeNeeded =
                (Boolean)
                        result
                                .get(0)
                                .getValue();


        boolean settlementNeeded =
                (Boolean)
                        result
                                .get(1)
                                .getValue();


        return new AutomationState(
                freezeNeeded,
                settlementNeeded
        );
    }


    // ============================================================
    // Generic eth_call
    // ============================================================

    private static List<Type>
    ethCall(Function function)
            throws Exception {


        String encoded =
                FunctionEncoder.encode(
                        function
                );


        EthCall response =
                web3j.ethCall(

                        Transaction.createEthCallTransaction(

                                credentials.getAddress(),

                                NETTING_ADDRESS,

                                encoded
                        ),

                        DefaultBlockParameterName.LATEST

                ).send();


        if (response.hasError()) {

            throw new RuntimeException(
                    "Contract call failed: "
                            + response
                            .getError()
                            .getMessage()
            );
        }


        return FunctionReturnDecoder.decode(

                response.getValue(),

                function
                        .getOutputParameters()
        );
    }


    // ============================================================
    // freezeWindow()
    // ============================================================

    private static TransactionReceipt
    sendFreezeWindow()
            throws Exception {


        Function function =
                new Function(
                        "freezeWindow",
                        Collections.emptyList(),
                        Collections.emptyList()
                );


        return sendTransaction(
                function,
                "freezeWindow"
        );
    }


    // ============================================================
    // executeWindow()
    // ============================================================

    private static TransactionReceipt
    sendExecuteWindow()
            throws Exception {


        Function function =
                new Function(
                        "executeWindow",
                        Collections.emptyList(),
                        Collections.emptyList()
                );


        return sendTransaction(
                function,
                "executeWindow"
        );
    }


    // ============================================================
    // Send transaction
    // ============================================================

    private static TransactionReceipt
    sendTransaction(
            Function function,
            String actionName
    )
            throws Exception {


        String encoded =
                FunctionEncoder.encode(
                        function
                );


        // --------------------------------------------------------
        // Gas price
        // --------------------------------------------------------

        BigInteger gasPrice =
                web3j
                        .ethGasPrice()
                        .send()
                        .getGasPrice();


        // --------------------------------------------------------
        // Gas limit
        // --------------------------------------------------------

        BigInteger gasLimit =
                BigInteger.valueOf(
                        500_000
                );


        // --------------------------------------------------------
        // Send transaction
        // --------------------------------------------------------

        var response =
                transactionManager.sendTransaction(

                        gasPrice,

                        gasLimit,

                        NETTING_ADDRESS,

                        encoded,

                        BigInteger.ZERO
                );


        if (response.hasError()) {

            throw new RuntimeException(
                    actionName
                            + " failed: "
                            + response
                            .getError()
                            .getMessage()
            );
        }


        String txHash =
                response.getTransactionHash();


        System.out.println(
                actionName
                        + " submitted: "
                        + txHash
        );


        // --------------------------------------------------------
        // Wait for receipt
        // --------------------------------------------------------

        return waitForReceipt(
                txHash
        );
    }


    // ============================================================
    // Wait for receipt
    // ============================================================

    private static TransactionReceipt
    waitForReceipt(
            String transactionHash
    )
            throws Exception {


        long timeoutMillis =
                RECEIPT_TIMEOUT_SECONDS
                        * 1000;


        long start =
                System.currentTimeMillis();


        while (
                System.currentTimeMillis()
                        - start
                        < timeoutMillis
        ) {


            var response =
                    web3j
                            .ethGetTransactionReceipt(
                                    transactionHash
                            )
                            .send();


            if (
                    response
                            .getTransactionReceipt()
                            .isPresent()
            ) {


                TransactionReceipt receipt =
                        response
                                .getTransactionReceipt()
                                .get();


                if (
                        !receipt
                                .isStatusOK()
                ) {

                    throw new RuntimeException(
                            "Transaction reverted: "
                                    + transactionHash
                    );
                }


                return receipt;
            }


            Thread.sleep(1000);
        }


        throw new RuntimeException(
                "Transaction receipt timeout: "
                        + transactionHash
        );
    }


    // ============================================================
    // Close WebSocket
    // ============================================================

    private static void closeConnection() {

        try {

            if (web3j != null) {
                web3j.shutdown();
            }

        } catch (Exception ignored) {
        }


        try {

            if (webSocketService != null) {
                webSocketService.close();
            }

        } catch (Exception ignored) {
        }
    }


    // ============================================================
    // Automation state
    // ============================================================

    private static class AutomationState {

        final boolean freezeNeeded;

        final boolean settlementNeeded;


        AutomationState(
                boolean freezeNeeded,
                boolean settlementNeeded
        ) {

            this.freezeNeeded =
                    freezeNeeded;

            this.settlementNeeded =
                    settlementNeeded;
        }
    }
}