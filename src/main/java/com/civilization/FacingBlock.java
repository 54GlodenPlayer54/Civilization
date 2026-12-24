package com.civilization;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.BlockBehaviour.Properties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Bloco 3D das construções: tem frente (vira pra quem coloca) e forma própria (ver BlockShapes).
 * O lado padrão é o sul: nas plantas o bloco fica encostado na parede norte, e as plantas e os mundos de antes da 0.46.0
 * não guardam o lado, então carregam com o padrão.
 */
abstract class FacingBlock extends Block {
    static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;
    private final Map<Direction, VoxelShape> shapes = new EnumMap<>(Direction.class);

    FacingBlock(String id, Properties properties) {
        super(properties.noOcclusion());
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.SOUTH));
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            this.shapes.put(dir, shape(BlockShapes.of(id), dir));
        }
    }

    // as caixas são desenhadas com a frente para o norte
    private static VoxelShape shape(double[][] boxes, Direction dir) {
        VoxelShape out = Shapes.empty();
        for (double[] b : boxes) {
            out = Shapes.or(out, switch (dir) {
                case EAST -> Block.box(16 - b[5], b[1], b[0], 16 - b[2], b[4], b[3]);
                case SOUTH -> Block.box(16 - b[3], b[1], 16 - b[5], 16 - b[0], b[4], 16 - b[2]);
                case WEST -> Block.box(b[2], b[1], 16 - b[3], b[5], b[4], 16 - b[0]);
                default -> Block.box(b[0], b[1], b[2], b[3], b[4], b[5]);
            });
        }

        return out.isEmpty() ? Shapes.block() : out.optimize();
    }

    /**
     * O melhor lado pra frente: de costas pra uma parede (wall) e sem nada na frente (free).
     * No empate vale o lado de agora.
     */
    static Direction best(Direction now, Predicate<Direction> wall, Predicate<Direction> free) {
        Direction best = now;
        int most = score(now, wall, free) * 2 + 1;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            int score = score(dir, wall, free) * 2;
            if (score > most) {
                best = dir;
                most = score;
            }
        }

        return best;
    }

    private static int score(Direction front, Predicate<Direction> wall, Predicate<Direction> free) {
        return (wall.test(front) ? 0 : 4) + (wall.test(front.getOpposite()) ? 2 : 0) + (free.test(front) ? 1 : 0);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return this.shapes.get(state.getValue(FACING));
    }

    // sem isto os moradores tentariam passar por dentro, porque o bloco não é mais um cubo inteiro
    @Override
    protected boolean isPathfindable(BlockState state, PathComputationType type) {
        return false;
    }
}
