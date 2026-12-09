trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     109.8     1.36     8.12
AndroidOwner:measureAndLayout                           124      59.5     0.48     1.63
animation                                                73      58.3     0.80     7.18
compose:lazy:prefetch:compose                            44      37.6     0.86     1.29
Compose:recompose                                        45      27.5     0.61     0.98
traversal                                                81      26.9     0.33     0.88
draw-VRI[MainActivity]                                   81      26.3     0.32     0.87
compose:lazy:prefetch:execute:urgent                     14      24.5     1.75     2.54
input                                                    81      24.0     0.30     0.60
VRI[MainActivity]                                        81      23.9     0.29     0.60
Record View#draw()                                       81      21.6     0.27     0.81
compose:lazy:prefetch:measure                            44      20.4     0.46     0.75
AndroidOwner:draw                                        81      19.1     0.24     0.80
AndroidOwner:onTouch                                     96      18.5     0.19     0.53
TextStringSimpleNode::measure                           107      15.8     0.15     0.43
compose:lazy:prefetch:apply                              44      15.2     0.34     0.60
PausedComposition:applyChanges                           44      14.6     0.33     0.58
AndroidOwner:outOfFrameExecutor                          44       5.5     0.13     0.26
Compose:recordChanges                                    44       5.4     0.12     0.29
Compose:deactivate                                       45       4.9     0.11     0.25
TextLayout:initLayout                                   104       4.6     0.04     0.14
postAndWait                                              81       4.1     0.05     0.08
Constructing StaticLayout                               104       3.1     0.03     0.08
Compose:onForgotten                                      64       2.6     0.04     0.18
Compose:onPositionedCallbacks                            79       1.4     0.02     0.03
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xe#         2       0.7     0.35     0.44
deliverInputEvent src=0x# eventTimeNano=# id=0xd#a        2       0.7     0.35     0.45
deliverInputEvent src=0x# eventTimeNano=# id=0xc13bb      1       0.7     0.69     0.69
ViewPostImeInputStage id=0xe#                             2       0.7     0.33     0.41
ViewPostImeInputStage id=0xd#a                            2       0.7     0.33     0.43
ViewPostImeInputStage id=0xc13bbe4b                       1       0.6     0.64     0.64
Compose:onRemembered                                     45       0.6     0.01     0.04
deliverInputEvent src=0x# eventTimeNano=# id=0xdafb9      1       0.6     0.56     0.56
ViewPostImeInputStage id=0xdafb9d60                       1       0.5     0.52     0.52
deliverInputEvent src=0x# eventTimeNano=# id=0xf#         2       0.5     0.25     0.29
deliverInputEvent src=0x# eventTimeNano=# id=0xf#b#       1       0.5     0.49     0.49
compose:lazy:prefetch:resolve-nested                     44       0.5     0.01     0.03
ViewPostImeInputStage id=0xf#                             2       0.5     0.23     0.27
ViewPostImeInputStage id=0xf#b#                           1       0.5     0.46     0.46

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     481.9     5.95     7.36
Drawing  0.00  0.00 #.00 #.00                            81     474.8     5.86     7.23
eglSwapBuffersWithDamageKHR                              81     441.0     5.44     6.71
egl::Surface::swapWithDamage                             81     440.5     5.44     6.71
WindowSurfaceVk::swapImpl                                81     440.2     5.43     6.70
WindowSurfaceVk::present                                 81     440.0     5.43     6.70
QueuePresentKHR                                          81     435.7     5.38     6.64
flush commands                                           81      20.8     0.26     0.40
~GraphicBuffer                                           81      16.4     0.20     0.46
freeBuffer                                               81      16.3     0.20     0.46
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.5     0.07     0.21
queueBuffer                                             162       9.6     0.06     0.15
ContextVk::flushAndSubmitCommands                       162       4.6     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.0     0.02     0.07
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.6     0.04     0.07
FillRectOp                                              796       3.5     0.00     0.08
Renderer::flushRenderPassCommands                       162       3.2     0.02     0.07
RenderPassCommandBufferHelper::flushToPrimary           162       3.0     0.02     0.07
AtlasTextOp                                             468       2.8     0.01     0.03
CircularRRectOp                                        1050       2.7     0.00     0.04
SecondaryCommandBuffer::executeCommands                 245       2.6     0.01     0.06
PathStencilCoverOp                                      162       2.6     0.02     0.05
syncFrameState                                           81       2.4     0.03     0.05
prepareTree                                              81       2.1     0.03     0.04
Renderer::flushOutsideRPCommands                         83       1.5     0.02     0.05
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.01     0.02
importBuffer                                             81       1.2     0.01     0.02
query                                                  1863       1.1     0.00     0.01
Acquire Swap Image Before Swap                           81       1.1     0.01     0.10
AcquireNextImageKHR                                      81       1.0     0.01     0.09
CommandQueue::submitCommands                            162       0.8     0.00     0.01
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.09
reportMetricsWithPresentTime                             81       0.7     0.01     0.02
DrawAtlasPathOp                                         162       0.7     0.00     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CircleOp                                                146       0.6     0.00     0.02
CommandQueue::queueSubmit                               162       0.5     0.00     0.01
dumpingMemoryStatistics                                  81       0.5     0.01     0.02
CALLBACK_ANIMATION                                       60       0.5     0.01     0.01
