//
//  BRChainParams.h
//
//  Created by Aaron Voisine on 1/10/18.
//  Copyright (c) 2019 breadwallet LLC
//
//  Permission is hereby granted, free of charge, to any person obtaining a copy
//  of this software and associated documentation files (the "Software"), to deal
//  in the Software without restriction, including without limitation the rights
//  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
//  copies of the Software, and to permit persons to whom the Software is
//  furnished to do so, subject to the following conditions:
//
//  The above copyright notice and this permission notice shall be included in
//  all copies or substantial portions of the Software.
//
//  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
//  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
//  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
//  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
//  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
//  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
//  THE SOFTWARE.

#ifndef BRChainParams_h
#define BRChainParams_h

#include "BRMerkleBlock.h"
#include "BRSet.h"
#include <assert.h>

typedef struct {
    uint32_t height;
    UInt256 hash;
    uint32_t timestamp;
    uint32_t target;
} BRCheckPoint;

typedef struct {
    const char * const *dnsSeeds; // NULL terminated array of dns seeds
    uint16_t standardPort;
    uint32_t magicNumber;
    uint64_t services;
    int (*verifyDifficulty)(const BRMerkleBlock *block, const BRSet *blockSet); // blockSet must have last 2016 blocks
    const BRCheckPoint *checkpoints;
    size_t checkpointsCount;
} BRChainParams;

static const char *BRMainNetDNSSeeds[] = {
    "aetherischain.go.ro", "node3.walletbuilders.com", "185.146.87.29", NULL};

static const char *BRTestNetDNSSeeds[] = {
    "testnet-seed.aetherischain.com.", NULL
};

// blockchain checkpoints - these are also used as starting points for partial chain downloads, so they must be at
// difficulty transition boundaries in order to verify the block difficulty at the immediately following transition
static const BRCheckPoint BRMainNetCheckpoints[] = {
    {       0, uint256("00000383d4720dfe966fd577db378c221703e7c7b9d3d7826e2f018365ccb72c"), 1765977484, 0x1e0fffff },
    {    5000, uint256("e61d261c02734a1d68315038386c215ce28c4cf02c7d73bf60f82226c923af1b"), 1768678224, 0x1b018c48 },
    {   10000, uint256("52527707a04f75e9a93ad51d42f1abda495c8911eb58765c4782f899e69b8ee0"), 1770158609, 0x1c00ce6f },
    {   15000, uint256("fe83a4026143f6ec8ac4192d254b0410f12e74cb3becaa7933e9f75dcedb9097"), 1771471728, 0x1a691e7c },
    {   20000, uint256("3b39bfc00e35baf7fe20e132c6b2eb30ea55a0aacfe6d94aded404b24594bf3f"), 1773293344, 0x1a2e7ea8 },
    {   25000, uint256("dd1fe7a70bd98ad22eca058a221b3692efcedcdb3fb10aac0b37f24da88a8700"), 1774623123, 0x1b6a43d3 },
    {   30000, uint256("23f63128483ba9230ef9ecc05c78a98a57e32bab45d76520eb88c5fd02cbcddc"), 1775860544, 0x1b00854a },
    {   35000, uint256("9cb45489cf4478bdb9f274ef3b0b349214d2be688fc613096c568246957a234e"), 1777127008, 0x1a398265 },
    {   40000, uint256("12567349d7b9f7594757dfea495984635549720b95d2dd74d5908a2ebbfc4a62"), 1778964880, 0x1a30494f },
    {   42336, uint256("a8e89ea57f8d6e1e0185b15b5a0550320db03015ac23d68df30c95ded601ac61"), 1780068624, 0x1a05697d },
    {   42828, uint256("63fcc73a3b4f50a35c5889a478b2aa3fad795d3174f626bdee441c796384c1e5"), 1780295376, 0x1a0b1392 },
    {   42870, uint256("14708299414b3b164da4c1078a6e39faad93d7cbde05105784af1026bb2085f9"), 1780314416, 0x1a146dfc },
    {   44000, uint256("b2c9049f8ee95756979bb59aadcc23d719b57559b78bfed3e3fbe6edfc467147"), 1780885200, 0x1a3ed9a9 },
    {   45000, uint256("6f32cd0c1076f291b2135703c2d18c76607cd505d8e3b288a5a8451e6c85fac6"), 1781362608, 0x1a3ed9a9 },
    {   45180, uint256("2232ec3697b578b0e88bd734833f63173f04b41aed0ffdce576a590dc8236c47"), 1781442016, 0x1a3ed9a9 }
};

static const BRCheckPoint BRTestNetCheckpoints[] = {
    {       0, uint256("0000c49c4fa2c83d1eddb9a0fa56d6a56034ce5ae077751ca3f3b89cf06ee46d"), 1765977484, 0x1e0ffff0 }
};

static int BRMainNetVerifyDifficulty(const BRMerkleBlock *block, const BRSet *blockSet)
{
    return 1;
}

static int BRTestNetVerifyDifficulty(const BRMerkleBlock *block, const BRSet *blockSet)
{
    return 1; // XXX skip testnet difficulty check for now
}

static const BRChainParams BRMainNetParams = {
    BRMainNetDNSSeeds,
    25198,      // standardPort
    0xb925ea63, // magicNumber
    0,          // services
    BRMainNetVerifyDifficulty,
    BRMainNetCheckpoints,
    sizeof(BRMainNetCheckpoints) / sizeof(*BRMainNetCheckpoints)};

static const BRChainParams BRTestNetParams = {
    BRTestNetDNSSeeds,
    35198,      // standardPort
    0xe60472b2, // magicNumber
    0,          // services
    BRTestNetVerifyDifficulty,
    BRTestNetCheckpoints,
    sizeof(BRTestNetCheckpoints) / sizeof(*BRTestNetCheckpoints)};

#endif // BRChainParams_h
