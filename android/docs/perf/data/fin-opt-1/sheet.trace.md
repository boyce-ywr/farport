trace window: 5369 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      57.9     0.72     1.92
animation                                                79      23.8     0.30     0.69
traversal                                                81      18.3     0.23     0.77
draw-VRI[MainActivity]                                   81      17.6     0.22     0.76
AndroidOwner:measureAndLayout                           110      16.5     0.15     0.39
input                                                    81      15.4     0.19     1.17
VRI[MainActivity]                                        81      15.2     0.19     1.17
Record View#draw()                                       81      13.4     0.17     0.70
AndroidOwner:draw                                        75      10.2     0.14     0.62
AndroidOwner:onTouch                                     96      10.2     0.11     1.00
Compose:recompose                                        33       6.9     0.21     0.38
compose:lazy:prefetch:compose                            19       5.9     0.31     0.40
Recomposer:recompose                                     14       3.9     0.28     0.53
postAndWait                                              81       3.7     0.05     0.09
compose:lazy:prefetch:apply                              19       3.7     0.19     0.26
PausedComposition:applyChanges                           19       3.5     0.19     0.25
compose:lazy:prefetch:measure                            19       3.3     0.17     0.26
TextStringSimpleNode::measure                            17       2.7     0.16     0.24
AndroidOwner:outOfFrameExecutor                          17       1.4     0.09     0.16
TextLayout:initLayout                                    17       1.3     0.08     0.14
Compose:deactivate                                       18       1.3     0.07     0.15
Constructing StaticLayout                                17       1.1     0.07     0.13
deliverInputEvent src=0x# eventTimeNano=# id=0xcfe2c      1       1.1     1.12     1.12
ViewPostImeInputStage id=0xcfe2c1d2                       1       1.1     1.10     1.10
Choreographer#scheduleVsyncLocked                        82       1.1     0.01     0.03
Compose:onPositionedCallbacks                            76       0.9     0.01     0.02
Compose:onForgotten                                      18       0.8     0.04     0.11
deliverInputEvent src=0x# eventTimeNano=# id=0xc#a        1       0.6     0.60     0.60
Compose:applyChanges                                     14       0.6     0.04     0.06
ViewPostImeInputStage id=0xc#a                            1       0.6     0.58     0.58
Compose:recordChanges                                    19       0.5     0.03     0.03
deliverInputEvent src=0x# eventTimeNano=# id=0xf#         3       0.5     0.18     0.29
deliverInputEvent src=0x# eventTimeNano=# id=0xd5ce8      1       0.5     0.52     0.52
compose:lazy:prefetch:execute:urgent                      1       0.5     0.50     0.50
ViewPostImeInputStage id=0xd5ce87c3                       1       0.5     0.48     0.48
ViewPostImeInputStage id=0xf#                             3       0.5     0.16     0.26
deliverInputEvent src=0x# eventTimeNano=# id=0xdbbe#      1       0.4     0.36     0.36
deliverInputEvent src=0x# eventTimeNano=# id=0xf3d5b      1       0.3     0.34     0.34
Choreographer#onVsync                                    81       0.3     0.00     0.05
ViewPostImeInputStage id=0xdbbe#b                         1       0.3     0.34     0.34

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80     705.6     8.82    15.08
Drawing  0.00  0.00 #.00 #.00                            80     699.0     8.74    15.01
eglSwapBuffersWithDamageKHR                              80     645.8     8.07     9.75
egl::Surface::swapWithDamage                             80     645.3     8.07     9.74
WindowSurfaceVk::swapImpl                                80     645.1     8.06     9.74
WindowSurfaceVk::present                                 80     644.9     8.06     9.73
QueuePresentKHR                                          80     636.6     7.96     9.57
flush commands                                           81      29.8     0.37     0.51
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      17.8     0.11     0.25
~GraphicBuffer                                           80      15.6     0.19     0.35
freeBuffer                                               80      15.5     0.19     0.35
queueBuffer                                             160       9.0     0.06     0.08
ContextVk::flushAndSubmitCommands                       162       8.7     0.05     0.15
reportMetricsWithPresentTime                             80       8.6     0.11     6.68
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       6.1     0.04     0.10
Renderer::flushRenderPassCommands                       162       5.6     0.03     0.11
RenderPassCommandBufferHelper::flushToPrimary           162       5.4     0.03     0.11
SecondaryCommandBuffer::executeCommands                 243       5.0     0.02     0.10
CircularRRectOp                                        2248       4.3     0.00     0.03
FillRectOp                                              324       3.8     0.01     0.11
DrawAtlasPathOp                                        2048       3.6     0.00     0.02
onFrameAvailable - VRI[MainActivity]#1(f:0,a:1)          80       3.4     0.04     0.06
PathStencilCoverOp                                      162       2.7     0.02     0.05
AtlasTextOp                                             770       2.6     0.00     0.02
Renderer::flushOutsideRPCommands                         81       2.6     0.03     0.09
syncFrameState                                           81       2.2     0.03     0.06
CircleOp                                               1222       2.0     0.00     0.02
prepareTree                                              81       2.0     0.02     0.05
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
acquireNextBufferLocked - VRI[MainActivity]#1(f:0,a:     33       1.2     0.04     0.05
importBuffer                                             80       1.2     0.01     0.03
query                                                  1862       1.1     0.00     0.01
Acquire Swap Image Before Swap                           81       1.0     0.01     0.03
AcquireNextImageKHR                                      81       0.9     0.01     0.03
CommandQueue::submitCommands                            162       0.9     0.01     0.02
dequeueBuffer - VRI[MainActivity]#1(BLAST Consumer)1     81       0.7     0.01     0.02
FillRRectOp                                             162       0.6     0.00     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.02
CommandQueue::queueSubmit                               162       0.6     0.00     0.01
